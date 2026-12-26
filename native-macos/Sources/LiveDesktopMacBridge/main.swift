import Foundation
import Darwin

// live-desktop-macos-bridge --socket <path> --parent-pid <pid>
// Started and owned by the Java backend. Exits when the backend dies or the socket cannot be served.

setvbuf(stdout, nil, _IONBF, 0)
if CommandLine.arguments.count >= 3, CommandLine.arguments[1] == "--bluetooth" {
    bluetoothChildMain(Array(CommandLine.arguments.dropFirst(2)))
}
var socketPath: String?
var parentPid: pid_t = 0
var index = 1
let arguments = CommandLine.arguments
while index < arguments.count {
    switch arguments[index] {
    case "--socket" where index + 1 < arguments.count: socketPath = arguments[index + 1]; index += 2
    case "--parent-pid" where index + 1 < arguments.count: parentPid = pid_t(arguments[index + 1]) ?? 0; index += 2
    default: index += 1
    }
}
guard let socketPath, parentPid > 1 else {
    FileHandle.standardError.write(Data("usage: live-desktop-macos-bridge --socket <path> --parent-pid <pid>\n".utf8))
    exit(64)
}

var socketPathForSignal = ""

func dispatch(_ operation: String, _ arguments: JSON) throws -> JSON {
    switch operation {
    case "bridge.health", "bridge.capabilities": return ["status": "ok", "operations": supportedOperations]
    case "radio.snapshot": return radioSnapshot()
    case "radio.set": return try radioSet(arguments)
    case "power.snapshot": return powerSnapshot()
    case "system.staticSnapshot": return staticSnapshot()
    case "system.ioCounters": return ioCounters()
    case "process.knownApps", "phoneLink.snapshot": return knownApps()
    case "media.artwork": return mediaArtwork(arguments)
    case "media.mute": return muteOperation()
    case "media.snapshot": return mediaSnapshot(providerName: normalizedProvider(arguments))
    case "media.play", "media.pause", "media.next", "media.previous", "media.shuffle":
        return mediaControl(operation, providerName: normalizedProvider(arguments))
    case "system.openUri", "browser.openUrl": return try openUri(operation, arguments)
    default: throw BridgeError.invalid("Unknown operation.")
    }
}

func normalizedProvider(_ arguments: JSON) -> String {
    let value = ((arguments["provider"] as? String) ?? "music").lowercased()
    return ["apple", "spotify", "music"].contains(value) ? value : "music"
}

// Watch the backend: if it goes away, so do we (and the socket file).
let server = BridgeServer(path: socketPath, parentPid: parentPid)
let watcher = DispatchSource.makeTimerSource(queue: .global())
watcher.schedule(deadline: .now() + 1, repeating: 1)
watcher.setEventHandler { if kill(parentPid, 0) != 0 { server.cleanup(); exit(0) } }
watcher.resume()
signal(SIGPIPE, SIG_IGN)
socketPathForSignal = socketPath
signal(SIGTERM) { _ in unlink(socketPathForSignal); exit(0) }

do { try server.start() } catch { exit(70) }
// NSWorkspace/AppKit calls are safe off the main thread for the read-only queries used here.
server.serve(dispatcher: dispatch)
server.cleanup()
