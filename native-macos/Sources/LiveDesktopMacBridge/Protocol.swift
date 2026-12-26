import Foundation

/// Protocol v1, shared with the Windows bridge: newline-delimited UTF-8 JSON.
/// Request: {protocolVersion, requestId, operation, arguments}. Response echoes version/ID with `ok`
/// and a `result` or `error {code, message}`. Limits: 16 KiB requests, 8 MiB responses.
let maxRequestBytes = 16 * 1024
let maxResponseBytes = 8 * 1024 * 1024

struct BridgeError: Error {
    let code: String
    let message: String
    static func invalid(_ message: String) -> BridgeError { .init(code: "INVALID_REQUEST", message: message) }
}

typealias JSON = [String: Any]

/// Operations the bridge accepts. There is deliberately no shell, file-path, registry or process-kill op.
let supportedOperations: [String] = [
    "bridge.health", "bridge.capabilities",
    "radio.snapshot", "radio.set",
    "power.snapshot", "system.staticSnapshot", "system.ioCounters",
    "process.knownApps", "phoneLink.snapshot",
    "media.snapshot", "media.artwork", "media.play", "media.pause", "media.next", "media.previous",
    "media.shuffle", "media.mute",
    "system.openUri", "browser.openUrl",
]

func errorEnvelope(requestId: String, _ error: BridgeError) -> JSON {
    ["protocolVersion": 1, "requestId": requestId, "ok": false,
     "error": ["code": error.code, "message": error.message]]
}

/// Parses one request line and returns the response envelope. Never throws; malformed input yields ok=false.
func processRequest(_ line: Data, dispatcher: (String, JSON) throws -> JSON) -> JSON {
    guard line.count <= maxRequestBytes,
          let object = try? JSONSerialization.jsonObject(with: line) as? JSON else {
        return errorEnvelope(requestId: "", .invalid("Request is not valid JSON or is too large."))
    }
    let id = (object["requestId"] as? String) ?? ""
    guard (object["protocolVersion"] as? Int) == 1 else {
        return errorEnvelope(requestId: id, .invalid("Unsupported protocol version."))
    }
    guard let operation = object["operation"] as? String, supportedOperations.contains(operation) else {
        return errorEnvelope(requestId: id, .invalid("Unknown operation."))
    }
    let arguments = (object["arguments"] as? JSON) ?? [:]
    do {
        let result = try dispatcher(operation, arguments)
        return ["protocolVersion": 1, "requestId": id, "ok": true, "result": result]
    } catch let error as BridgeError {
        return errorEnvelope(requestId: id, error)
    } catch {
        return errorEnvelope(requestId: id, BridgeError(code: "MACOS_ERROR", message: "macOS operation failed."))
    }
}

func encodeLine(_ envelope: JSON) -> Data {
    var data = (try? JSONSerialization.data(withJSONObject: envelope, options: [.sortedKeys])) ?? Data("{}".utf8)
    if data.count > maxResponseBytes {
        data = (try? JSONSerialization.data(withJSONObject: errorEnvelope(
            requestId: (envelope["requestId"] as? String) ?? "",
            BridgeError(code: "RESPONSE_TOO_LARGE", message: "Response exceeded the size limit.")))) ?? Data()
    }
    data.append(0x0A)
    return data
}
