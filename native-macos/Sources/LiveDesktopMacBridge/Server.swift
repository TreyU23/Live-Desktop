import Foundation
import Darwin

/// A single-peer Unix domain socket server. The socket lives in a 0700 directory made by the backend,
/// is chmod 0600, and the accepted peer must be the same user AND the backend's PID.
final class BridgeServer {
    let path: String
    let parentPid: pid_t
    private var listener: Int32 = -1

    init(path: String, parentPid: pid_t) { self.path = path; self.parentPid = parentPid }

    func start() throws {
        listener = socket(AF_UNIX, SOCK_STREAM, 0)
        guard listener >= 0 else { throw BridgeError(code: "SOCKET", message: "socket() failed") }
        unlink(path)
        var address = sockaddr_un()
        address.sun_family = sa_family_t(AF_UNIX)
        let capacity = MemoryLayout.size(ofValue: address.sun_path)
        guard path.utf8.count < capacity else { throw BridgeError(code: "SOCKET", message: "socket path too long") }
        withUnsafeMutablePointer(to: &address.sun_path) {
            $0.withMemoryRebound(to: CChar.self, capacity: capacity) { _ = strlcpy($0, path, capacity) }
        }
        let bound = withUnsafePointer(to: &address) {
            $0.withMemoryRebound(to: sockaddr.self, capacity: 1) {
                bind(listener, $0, socklen_t(MemoryLayout<sockaddr_un>.size))
            }
        }
        guard bound == 0, chmod(path, 0o600) == 0, listen(listener, 1) == 0 else {
            throw BridgeError(code: "SOCKET", message: "bind/listen failed")
        }
    }

    func cleanup() { if listener >= 0 { close(listener) }; unlink(path) }

    /// Accepts peers until the parent exits. Serial: one request at a time, like the Windows bridge.
    func serve(dispatcher: @escaping (String, JSON) throws -> JSON) {
        while true {
            let client = accept(listener, nil, nil)
            if client < 0 { if errno == EINTR { continue }; return }
            if !verify(client) { close(client); continue }
            handle(client, dispatcher: dispatcher)
            close(client)
        }
    }

    private func verify(_ client: Int32) -> Bool {
        var uid: uid_t = 0, gid: gid_t = 0
        guard getpeereid(client, &uid, &gid) == 0, uid == geteuid() else { return false }
        var peerPid: pid_t = 0
        var length = socklen_t(MemoryLayout<pid_t>.size)
        // LOCAL_PEERPID (0x002) at level SOL_LOCAL (0) is the connected process's PID.
        guard getsockopt(client, 0, 0x002, &peerPid, &length) == 0, peerPid == parentPid else { return false }
        return true
    }

    private func handle(_ client: Int32, dispatcher: (String, JSON) throws -> JSON) {
        var buffer = Data()
        var chunk = [UInt8](repeating: 0, count: 4096)
        while true {
            let count = read(client, &chunk, chunk.count)
            if count <= 0 { return }  // disconnected: the backend resets and reconnects
            buffer.append(chunk, count: count)
            while let newline = buffer.firstIndex(of: 0x0A) {
                let line = buffer.subdata(in: buffer.startIndex..<newline)
                buffer.removeSubrange(buffer.startIndex...newline)
                let response = encodeLine(processRequest(line, dispatcher: dispatcher))
                if !writeAll(client, response) { return }
            }
            if buffer.count > maxRequestBytes { return }  // oversized request: drop the peer
        }
    }

    private func writeAll(_ fd: Int32, _ data: Data) -> Bool {
        var offset = 0
        return data.withUnsafeBytes { raw -> Bool in
            while offset < data.count {
                let written = write(fd, raw.baseAddress! + offset, data.count - offset)
                if written <= 0 { if errno == EINTR { continue }; return false }
                offset += written
            }
            return true
        }
    }
}
