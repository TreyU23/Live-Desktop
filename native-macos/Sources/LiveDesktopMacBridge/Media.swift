import Foundation
import AppKit
import CoreAudio

// MARK: - AppleScript runner (fixed scripts only; no caller text is ever interpolated)

func runAppleScript(_ script: String, timeout: TimeInterval = 4) -> String? {
    let process = Process()
    process.executableURL = URL(fileURLWithPath: "/usr/bin/osascript")
    process.arguments = ["-e", script]
    let output = Pipe()
    process.standardOutput = output
    process.standardError = FileHandle.nullDevice
    let done = DispatchSemaphore(value: 0)
    process.terminationHandler = { _ in done.signal() }
    do { try process.run() } catch { return nil }
    if done.wait(timeout: .now() + timeout) == .timedOut { process.terminate(); return nil }
    guard process.terminationStatus == 0 else { return nil }
    let data = output.fileHandleForReading.readDataToEndOfFile()
    return String(data: data, encoding: .utf8)?.trimmingCharacters(in: .whitespacesAndNewlines)
}

// MARK: - providers

struct MediaProvider {
    let key: String           // "apple" | "spotify"
    let displayName: String
    let appName: String
    let bundleId: String
    var isRunning: Bool { NSWorkspace.shared.runningApplications.contains { $0.bundleIdentifier == bundleId } }
}

let appleMusic = MediaProvider(key: "apple", displayName: "Apple Music", appName: "Music", bundleId: "com.apple.Music")
let spotify = MediaProvider(key: "spotify", displayName: "Spotify", appName: "Spotify", bundleId: "com.spotify.client")

struct NowPlaying {
    var state: String
    var title: String, artist: String, album: String
    var elapsed: Double, duration: Double
    var shuffled: Bool
    var trackId: String
    var artworkUrl: String?
}

private let separator = "\u{1F}"
private func number(_ text: String) -> Double { Double(text.replacingOccurrences(of: ",", with: ".")) ?? 0 }

func readNowPlaying(_ provider: MediaProvider) -> NowPlaying? {
    guard provider.isRunning else { return nil }
    let script: String
    if provider.key == "apple" {
        script = """
        tell application "Music"
          set st to player state as string
          if st is "stopped" then return st
          set t to current track
          set s to (ASCII character 31)
          return st & s & (name of t) & s & (artist of t) & s & (album of t) & s & (player position as string) & s & (duration of t as string) & s & (shuffle enabled as string) & s & (database ID of t as string) & s & ""
        end tell
        """
    } else {
        script = """
        tell application "Spotify"
          set st to player state as string
          if st is "stopped" then return st
          set t to current track
          set s to (ASCII character 31)
          return st & s & (name of t) & s & (artist of t) & s & (album of t) & s & (player position as string) & s & ((duration of t) / 1000 as string) & s & (shuffling as string) & s & (id of t) & s & (artwork url of t)
        end tell
        """
    }
    guard let raw = runAppleScript(script) else { return nil }
    let parts = raw.components(separatedBy: separator)
    guard parts.count >= 9 else {
        return NowPlaying(state: raw, title: "", artist: "", album: "", elapsed: 0, duration: 0, shuffled: false, trackId: "")
    }
    return NowPlaying(state: parts[0], title: parts[1], artist: parts[2], album: parts[3],
                      elapsed: number(parts[4]), duration: number(parts[5]), shuffled: parts[6] == "true",
                      trackId: parts[7], artworkUrl: parts[8].isEmpty ? nil : parts[8])
}

func resolveProvider(_ name: String) -> MediaProvider? {
    switch name {
    case "apple": return appleMusic
    case "spotify": return spotify
    default:
        // Generic "music": whichever session is playing, else a paused one.
        let states = [appleMusic, spotify].compactMap { provider in readNowPlaying(provider).map { (provider, $0) } }
        return states.first { $0.1.state == "playing" }?.0 ?? states.first { $0.1.state == "paused" }?.0
    }
}

// MARK: - audio mute (default output device)

func defaultOutputDevice() -> AudioDeviceID? {
    var device = AudioDeviceID(0)
    var size = UInt32(MemoryLayout<AudioDeviceID>.size)
    var address = AudioObjectPropertyAddress(mSelector: kAudioHardwarePropertyDefaultOutputDevice,
                                             mScope: kAudioObjectPropertyScopeGlobal, mElement: kAudioObjectPropertyElementMain)
    guard AudioObjectGetPropertyData(AudioObjectID(kAudioObjectSystemObject), &address, 0, nil, &size, &device) == noErr,
          device != kAudioObjectUnknown else { return nil }
    return device
}

private func muteAddress(_ element: UInt32) -> AudioObjectPropertyAddress {
    AudioObjectPropertyAddress(mSelector: kAudioDevicePropertyMute, mScope: kAudioDevicePropertyScopeOutput, mElement: element)
}

/// Mute state: the main element if present, else channels 1 and 2 (muted only when all present are muted).
func readMuted() -> Bool? {
    guard let device = defaultOutputDevice() else { return nil }
    var states: [Bool] = []
    for element: UInt32 in [kAudioObjectPropertyElementMain, 1, 2] {
        var address = muteAddress(element)
        guard AudioObjectHasProperty(device, &address) else { continue }
        var value: UInt32 = 0
        var size = UInt32(MemoryLayout<UInt32>.size)
        if AudioObjectGetPropertyData(device, &address, 0, nil, &size, &value) == noErr { states.append(value != 0) }
        if element == kAudioObjectPropertyElementMain, !states.isEmpty { break }
    }
    return states.isEmpty ? nil : states.allSatisfy { $0 }
}

func setMuted(_ muted: Bool) -> Bool {
    guard let device = defaultOutputDevice() else { return false }
    var applied = false
    for element: UInt32 in [kAudioObjectPropertyElementMain, 1, 2] {
        var address = muteAddress(element)
        var settable: DarwinBoolean = false
        guard AudioObjectHasProperty(device, &address),
              AudioObjectIsPropertySettable(device, &address, &settable) == noErr, settable.boolValue else { continue }
        var value: UInt32 = muted ? 1 : 0
        if AudioObjectSetPropertyData(device, &address, 0, nil, UInt32(MemoryLayout<UInt32>.size), &value) == noErr { applied = true }
        if element == kAudioObjectPropertyElementMain, applied { break }
    }
    return applied
}

func muteOperation() -> JSON {
    guard let before = readMuted() else {
        return ["muted": NSNull(), "actionSucceeded": false, "detail": "The default output device has no mute control."]
    }
    let ok = setMuted(!before)
    let after = readMuted()
    return ["muted": after as Any? ?? NSNull(), "actionSucceeded": ok && after == !before,
            "detail": ok ? "Updated macOS system audio mute." : "macOS did not change system audio mute."]
}

// MARK: - artwork cache (opaque versions, 4 entries, 4 MiB each)

final class ArtworkCache {
    static let shared = ArtworkCache()
    private let maxEntries = 4, maxBytes = 4 * 1024 * 1024
    private var entries: [(version: String, key: String, data: Data)] = []
    private var sequence = 0
    private let lock = NSLock()

    static func contentType(_ data: Data) -> String? {
        let b = [UInt8](data.prefix(12))
        if b.starts(with: [0x89, 0x50, 0x4E, 0x47]) { return "image/png" }
        if b.starts(with: [0xFF, 0xD8, 0xFF]) { return "image/jpeg" }
        if b.starts(with: Array("GIF8".utf8)) { return "image/gif" }
        if b.count >= 12, Array(b[0..<4]) == Array("RIFF".utf8), Array(b[8..<12]) == Array("WEBP".utf8) { return "image/webp" }
        return nil
    }

    func version(forKey key: String) -> String? {
        lock.lock(); defer { lock.unlock() }
        return entries.first { $0.key == key }?.version
    }

    func store(_ data: Data, key: String) -> String? {
        guard data.count <= maxBytes, ArtworkCache.contentType(data) != nil else { return nil }
        lock.lock(); defer { lock.unlock() }
        sequence += 1
        var hash: UInt64 = 1469598103934665603
        for byte in key.utf8 { hash = (hash ^ UInt64(byte)) &* 1099511628211 }
        // Versions are opaque digit triples, scoped to this bridge process (bridge pid, counter, key hash).
        let version = "\(getpid())-\(sequence)-\(hash)"
        entries.append((version, key, data))
        if entries.count > maxEntries { entries.removeFirst() }
        return version
    }

    func dataURL(version: String) -> String? {
        lock.lock(); defer { lock.unlock() }
        guard let entry = entries.first(where: { $0.version == version }),
              let type = ArtworkCache.contentType(entry.data) else { return nil }
        return "data:\(type);base64,\(entry.data.base64EncodedString())"
    }
}

private func fetchArtwork(_ provider: MediaProvider, _ now: NowPlaying) -> Data? {
    if provider.key == "apple" {
        let directory = NSTemporaryDirectory() + "ld-art-\(getpid())"
        try? FileManager.default.createDirectory(atPath: directory, withIntermediateDirectories: true,
                                                 attributes: [.posixPermissions: 0o700])
        let path = directory + "/cover"
        defer { try? FileManager.default.removeItem(atPath: path) }
        let script = """
        tell application "Music"
          try
            set d to raw data of artwork 1 of current track
            set f to POSIX file "\(path)"
            set h to open for access f with write permission
            set eof of h to 0
            write d to h
            close access h
            return "ok"
          on error
            try
              close access (POSIX file "\(path)")
            end try
            return "none"
          end try
        end tell
        """
        guard runAppleScript(script, timeout: 6) == "ok", let data = FileManager.default.contents(atPath: path) else { return nil }
        return data
    }
    // Spotify exposes only a URL. Fetch HTTPS from Spotify's image CDN only.
    guard let text = now.artworkUrl, let url = URL(string: text), url.scheme == "https",
          let host = url.host?.lowercased(), host == "scdn.co" || host.hasSuffix(".scdn.co") else { return nil }
    var request = URLRequest(url: url, timeoutInterval: 3)
    request.httpShouldHandleCookies = false
    let done = DispatchSemaphore(value: 0)
    var result: Data?
    URLSession(configuration: .ephemeral).dataTask(with: request) { data, response, _ in
        if let http = response as? HTTPURLResponse, http.statusCode == 200 { result = data }
        done.signal()
    }.resume()
    _ = done.wait(timeout: .now() + 4)
    return result
}

// MARK: - operations

private func nothingPlaying(_ provider: MediaProvider?, name: String, ready: Bool, detail: String) -> JSON {
    let label = provider?.displayName ?? (name == "spotify" ? "Spotify" : name == "apple" ? "Apple Music" : "Music")
    return ["available": ready, "ready": ready, "playing": false, "title": "Nothing playing", "artist": label,
            "album": "Start a track in \(label) or the web player", "artwork": "/assets/album-cover.png",
            "elapsed": 0, "duration": 0, "shuffled": false, "muted": readMuted() as Any? ?? NSNull(), "detail": detail]
}

func mediaSnapshot(providerName: String, actionSucceeded: Bool? = nil) -> JSON {
    guard let provider = resolveProvider(providerName), let now = readNowPlaying(provider), now.state != "stopped",
          !now.title.isEmpty || now.state == "playing" || now.state == "paused" else {
        return nothingPlaying(resolveProvider(providerName), name: providerName, ready: resolveProvider(providerName)?.isRunning ?? false,
                              detail: "Start playback once, then Live Desktop can control it through macOS.")
    }
    let cacheKey = provider.key + ":" + now.trackId
    var version = ArtworkCache.shared.version(forKey: cacheKey)
    if version == nil, let data = fetchArtwork(provider, now) { version = ArtworkCache.shared.store(data, key: cacheKey) }
    var result: JSON = [
        "available": true, "ready": true, "source": provider.bundleId,
        "playing": now.state == "playing",
        "status": now.state == "playing" ? "Playing" : now.state == "paused" ? "Paused" : "Stopped",
        "title": now.title.isEmpty ? "Untitled track" : now.title,
        "artist": now.artist.isEmpty ? "Unknown artist" : now.artist,
        "album": now.album.isEmpty ? provider.displayName : now.album,
        "elapsed": max(0, now.elapsed), "duration": max(0, now.duration),
        "shuffled": now.shuffled, "muted": readMuted() as Any? ?? NSNull(),
        "detail": "Controlled locally through \(provider.displayName).",
    ]
    if let version { result["artwork"] = "/api/integrations/media-session/artwork/\(version)" }
    if let actionSucceeded {
        result["actionSucceeded"] = actionSucceeded
        if !actionSucceeded { result["detail"] = "\(provider.displayName) rejected the action." }
    }
    return result
}

func mediaControl(_ operation: String, providerName: String) -> JSON {
    guard let provider = resolveProvider(providerName), provider.isRunning else {
        var result = mediaSnapshot(providerName: providerName)
        result["actionSucceeded"] = false
        return result
    }
    let command: String
    switch operation {
    case "media.play": command = "play"
    case "media.pause": command = "pause"
    case "media.next": command = "next track"
    case "media.previous": command = "previous track"
    default: command = provider.key == "apple" ? "set shuffle enabled to not shuffle enabled" : "set shuffling to not shuffling"
    }
    let succeeded = runAppleScript("tell application \"\(provider.appName)\" to \(command)") != nil
    Thread.sleep(forTimeInterval: 0.2)  // let the player publish the new state before re-reading
    return mediaSnapshot(providerName: provider.key, actionSucceeded: succeeded)
}

func mediaArtwork(_ arguments: JSON) -> JSON {
    guard let version = arguments["version"] as? String,
          version.range(of: "^[0-9]{1,20}-[0-9]{1,20}-[0-9]{1,20}$", options: .regularExpression) != nil,
          let url = ArtworkCache.shared.dataURL(version: version) else { return ["available": false] }
    return ["data": url]
}
