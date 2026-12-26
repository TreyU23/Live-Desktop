import Foundation
import AppKit
import IOKit
import IOKit.ps
import CoreWLAN
import Metal
import Darwin

// MARK: - helpers

func sysctlString(_ name: String) -> String? {
    var size = 0
    guard sysctlbyname(name, nil, &size, nil, 0) == 0, size > 0 else { return nil }
    var buffer = [CChar](repeating: 0, count: size)
    guard sysctlbyname(name, &buffer, &size, nil, 0) == 0 else { return nil }
    return String(cString: buffer)
}

func sysctlInt(_ name: String) -> Int? {
    var value: Int64 = 0
    var size = MemoryLayout<Int64>.size
    if sysctlbyname(name, &value, &size, nil, 0) == 0 { return Int(value) }
    var small: Int32 = 0
    size = MemoryLayout<Int32>.size
    return sysctlbyname(name, &small, &size, nil, 0) == 0 ? Int(small) : nil
}

// MARK: - power

func powerSnapshot() -> JSON {
    guard let info = IOPSCopyPowerSourcesInfo()?.takeRetainedValue(),
          let list = IOPSCopyPowerSourcesList(info)?.takeRetainedValue() as? [CFTypeRef] else {
        return ["available": false, "percent": NSNull(), "detail": "Unavailable"]
    }
    for source in list {
        guard let description = IOPSGetPowerSourceDescription(info, source)?.takeUnretainedValue() as? JSON,
              (description[kIOPSTypeKey] as? String) == kIOPSInternalBatteryType else { continue }
        let current = description[kIOPSCurrentCapacityKey] as? Int ?? 0
        let maximum = max(description[kIOPSMaxCapacityKey] as? Int ?? 100, 1)
        let percent = min(100, max(0, Int((Double(current) / Double(maximum) * 100).rounded())))
        let charging = (description[kIOPSIsChargingKey] as? Bool) == true
        let onAC = (description[kIOPSPowerSourceStateKey] as? String) == kIOPSACPowerValue
        return ["available": true, "percent": percent,
                "detail": charging ? "Charging" : onAC ? "Connected" : "Discharging"]
    }
    // No internal battery: a desktop Mac. A real reading always carries a `percent` key.
    return ["available": false, "percent": NSNull(), "detail": "Desktop power"]
}

// MARK: - static device / OS info

func staticSnapshot() -> JSON {
    let arch = sysctlString("hw.machine") ?? "unknown"
    let appleSilicon = arch.hasPrefix("arm")
    let graphics: [JSON] = MTLCopyAllDevices().map { ["name": $0.name, "driverVersion": "Unavailable"] }
    var platformUUID = "Unavailable"
    let entry = IORegistryEntryFromPath(kIOMainPortDefault, "IOService:/")
    if entry != 0 {
        if let value = IORegistryEntryCreateCFProperty(entry, kIOPlatformUUIDKey as CFString, kCFAllocatorDefault, 0)?
            .takeRetainedValue() as? String { platformUUID = value }
        IOObjectRelease(entry)
    }
    let model = sysctlString("hw.model") ?? "Unavailable"
    let device: JSON = [
        "manufacturer": "Apple",
        "model": model,
        "processorName": sysctlString("machdep.cpu.brand_string") ?? (appleSilicon ? "Apple silicon" : "Unavailable"),
        "processorCores": sysctlInt("hw.physicalcpu") ?? 0,
        "processorLogicalProcessors": sysctlInt("hw.logicalcpu") ?? 0,
        // Apple silicon does not expose a maximum clock; Intel Macs may.
        "maxClockMhz": (sysctlInt("hw.cpufrequency_max") ?? 0) / 1_000_000,
        "installedMemoryBytes": sysctlInt("hw.memsize") ?? 0,
        "graphics": graphics,
        "systemType": appleSilicon ? "Apple silicon (\(arch))" : "Intel (\(arch))",
        "productId": model,
        "deviceId": platformUUID,
    ]
    let version = ProcessInfo.processInfo.operatingSystemVersion
    let versionString = "\(version.majorVersion).\(version.minorVersion).\(version.patchVersion)"
    let os: JSON = [
        "edition": "macOS",
        "version": "\(version.majorVersion).\(version.minorVersion)",
        "osVersion": versionString,
        "build": sysctlString("kern.osversion") ?? "Unavailable",
        "installedOn": "Unavailable",
        "architecture": arch,
    ]
    // The `windows` key name is kept for protocol compatibility: it carries the OS description.
    return ["device": device, "windows": os]
}

// MARK: - I/O counters

func ioCounters() -> JSON {
    var networkIn: UInt64 = 0, networkOut: UInt64 = 0
    var addresses: UnsafeMutablePointer<ifaddrs>?
    if getifaddrs(&addresses) == 0 {
        var cursor = addresses
        while let item = cursor {
            let entry = item.pointee
            let name = String(cString: entry.ifa_name)
            let flags = Int32(entry.ifa_flags)
            // Physical-style interfaces only: skip loopback and virtual tunnels/bridges/AirDrop.
            let virtual = ["lo", "utun", "awdl", "llw", "bridge", "ap", "gif", "stf", "anpi", "vmenet"]
                .contains { name.hasPrefix($0) }
            if let address = entry.ifa_addr, address.pointee.sa_family == UInt8(AF_LINK),
               flags & IFF_UP != 0, flags & IFF_LOOPBACK == 0, !virtual,
               let data = entry.ifa_data?.assumingMemoryBound(to: if_data.self) {
                networkIn += UInt64(data.pointee.ifi_ibytes)
                networkOut += UInt64(data.pointee.ifi_obytes)
            }
            cursor = entry.ifa_next
        }
        freeifaddrs(addresses)
    }
    var diskRead: UInt64 = 0, diskWrite: UInt64 = 0
    var diskAvailable = false
    var iterator: io_iterator_t = 0
    if IOServiceGetMatchingServices(kIOMainPortDefault, IOServiceMatching("IOBlockStorageDriver"), &iterator) == KERN_SUCCESS {
        var service = IOIteratorNext(iterator)
        while service != 0 {
            if let stats = IORegistryEntryCreateCFProperty(service, "Statistics" as CFString, kCFAllocatorDefault, 0)?
                .takeRetainedValue() as? JSON {
                diskRead += (stats["Bytes (Read)"] as? NSNumber)?.uint64Value ?? 0
                diskWrite += (stats["Bytes (Write)"] as? NSNumber)?.uint64Value ?? 0
                diskAvailable = true
            }
            IOObjectRelease(service)
            service = IOIteratorNext(iterator)
        }
        IOObjectRelease(iterator)
    }
    return ["networkInBytes": networkIn, "networkOutBytes": networkOut,
            "diskReadBytes": diskRead, "diskWriteBytes": diskWrite, "diskAvailable": diskAvailable]
}

// MARK: - running apps

/// Bundle identifiers mapped to the stable keys the backend's KNOWN_APPS table uses.
let knownBundles: [String: String] = [
    "com.microsoft.VSCode": "code", "com.figma.Desktop": "figma", "com.apple.Safari": "safari",
    "com.google.Chrome": "chrome", "com.microsoft.edgemac": "msedge", "com.microsoft.Excel": "excel",
    "com.microsoft.Powerpoint": "powerpnt", "com.apple.Music": "applemusic", "com.spotify.client": "spotify",
    "com.tinyspeck.slackmacgap": "slack", "com.microsoft.teams2": "teams", "com.apple.dt.Xcode": "xcode",
]

func knownApps() -> JSON {
    var found = Set<String>()
    for app in NSWorkspace.shared.runningApplications {
        if let id = app.bundleIdentifier, let key = knownBundles[id] { found.insert(key) }
    }
    return ["processes": found.sorted(), "phoneLinkInstalled": false, "phoneLinkRunning": false]
}

// MARK: - radios

typealias BluetoothGetState = @convention(c) () -> Int32
typealias BluetoothSetState = @convention(c) (Int32) -> Int32

/// IOBluetooth exposes power state only through these long-standing C entry points (the same ones
/// `blueutil` uses). Touching them can make macOS abort the calling process when Bluetooth privacy
/// permission is missing, so they only ever run in a short-lived child copy of this binary
/// (`--bluetooth get|set 0|1`). A crash there reads as "unavailable", never as a dead bridge.
func bluetoothChild(_ arguments: [String]) -> String? {
    let process = Process()
    process.executableURL = URL(fileURLWithPath: CommandLine.arguments[0]).resolvingSymlinksInPath()
    process.arguments = ["--bluetooth"] + arguments
    let output = Pipe()
    process.standardOutput = output
    process.standardError = FileHandle.nullDevice
    let done = DispatchSemaphore(value: 0)
    process.terminationHandler = { _ in done.signal() }
    do { try process.run() } catch { return nil }
    if done.wait(timeout: .now() + 4) == .timedOut { process.terminate(); return nil }
    guard process.terminationStatus == 0 else { return nil }
    return String(data: output.fileHandleForReading.readDataToEndOfFile(), encoding: .utf8)?
        .trimmingCharacters(in: .whitespacesAndNewlines)
}

func bluetoothPowered() -> Bool? {
    guard let answer = bluetoothChild(["get"]) else { return nil }
    return answer == "1" ? true : answer == "0" ? false : nil
}

func setBluetooth(_ enabled: Bool) -> Bool { bluetoothChild(["set", enabled ? "1" : "0"]) != nil }

/// Runs inside the child process only.
func bluetoothChildMain(_ arguments: [String]) -> Never {
    guard let handle = dlopen("/System/Library/Frameworks/IOBluetooth.framework/IOBluetooth", RTLD_LAZY),
          let getter = dlsym(handle, "IOBluetoothPreferenceGetControllerPowerState") else { exit(1) }
    let get = unsafeBitCast(getter, to: BluetoothGetState.self)
    if arguments.first == "set", arguments.count == 2 {
        guard let setter = dlsym(handle, "IOBluetoothPreferenceSetControllerPowerState") else { exit(1) }
        _ = unsafeBitCast(setter, to: BluetoothSetState.self)(arguments[1] == "1" ? 1 : 0)
        print("ok")
    } else {
        print(get() != 0 ? "1" : "0")
    }
    exit(0)
}

func radioState(available: Bool, enabled: Bool) -> JSON {
    ["available": available, "enabled": enabled, "state": available ? (enabled ? "On" : "Off") : "Unavailable"]
}

func radioSnapshot() -> JSON {
    let wifi = CWWiFiClient.shared().interface()
    let bluetooth = bluetoothPowered()
    return ["available": true,
            "wifi": radioState(available: wifi != nil, enabled: wifi?.powerOn() ?? false),
            "bluetooth": radioState(available: bluetooth != nil, enabled: bluetooth ?? false)]
}

func radioSet(_ arguments: JSON) throws -> JSON {
    guard let control = arguments["control"] as? String, control == "wifi" || control == "bluetooth" else {
        throw BridgeError.invalid("Unknown radio control.")
    }
    guard let enabled = arguments["enabled"] as? Bool else { throw BridgeError.invalid("enabled must be a boolean.") }
    var final = false
    if control == "wifi" {
        guard let interface = CWWiFiClient.shared().interface() else {
            throw BridgeError(code: "RADIO_UNAVAILABLE", message: "No Wi-Fi adapter was found.")
        }
        do { try interface.setPower(enabled) }
        catch { throw BridgeError(code: "ACCESS_DENIED", message: "macOS did not allow changing Wi-Fi power.") }
        final = interface.powerOn()
    } else {
        guard bluetoothPowered() != nil, setBluetooth(enabled) else {
            throw BridgeError(code: "RADIO_UNAVAILABLE", message: "Bluetooth power control is unavailable.")
        }
        // Confirm for up to 1.5 s, like the Windows bridge's radio confirmation.
        let deadline = Date().addingTimeInterval(1.5)
        repeat { final = bluetoothPowered() ?? false; if final == enabled { break }; Thread.sleep(forTimeInterval: 0.1) }
        while Date() < deadline
    }
    return ["available": true, "control": control, "enabled": final, "state": final ? "On" : "Off",
            "status": final == enabled ? "completed" : "pending"]
}

// MARK: - opening things

let allowedSystemUris: Set<String> = [
    "x-apple.systempreferences:com.apple.wifi-settings-extension",
    "x-apple.systempreferences:com.apple.BluetoothSettings",
    "x-apple.systempreferences:com.apple.Focus-Settings.extension",
    "x-apple.systempreferences:com.apple.Displays-Settings.extension",
    "x-apple.systempreferences:com.apple.preference.security?Privacy_Microphone",
    "x-apple.systempreferences:com.apple.Battery-Settings.extension",
    "applecalendar:", "spotify:",
]

func openUri(_ operation: String, _ arguments: JSON) throws -> JSON {
    guard let text = arguments["uri"] as? String, text.count <= 2000 else { throw BridgeError.invalid("uri is required.") }
    if operation == "browser.openUrl" {
        guard let url = URL(string: text), let scheme = url.scheme?.lowercased(),
              scheme == "http" || scheme == "https", url.host != nil else {
            throw BridgeError.invalid("Only HTTP and HTTPS URLs are allowed.")
        }
        guard NSWorkspace.shared.open(url) else { throw BridgeError(code: "OPEN_FAILED", message: "macOS could not open the URL.") }
        return ["opened": text]
    }
    guard allowedSystemUris.contains(text) else { throw BridgeError.invalid("System URI is not allowlisted.") }
    if text == "applecalendar:" {
        // A neutral token for "the Calendar app"; opened by bundle identifier, not by scheme.
        guard let url = NSWorkspace.shared.urlForApplication(withBundleIdentifier: "com.apple.iCal") else {
            throw BridgeError(code: "OPEN_FAILED", message: "Calendar is not installed.")
        }
        NSWorkspace.shared.openApplication(at: url, configuration: NSWorkspace.OpenConfiguration())
        return ["opened": text]
    }
    guard let url = URL(string: text), NSWorkspace.shared.open(url) else {
        throw BridgeError(code: "OPEN_FAILED", message: "macOS could not open the target.")
    }
    return ["opened": text]
}
