// swift-tools-version:5.9
import PackageDescription

let package = Package(
    name: "LiveDesktopMac",
    platforms: [.macOS(.v13)],
    targets: [
        .executableTarget(
            name: "live-desktop-macos-bridge",
            path: "Sources/LiveDesktopMacBridge",
            exclude: ["Info.plist"],
            // Embed the Info.plist so macOS can show Bluetooth/Automation prompts instead of aborting.
            linkerSettings: [.unsafeFlags(["-Xlinker", "-sectcreate", "-Xlinker", "__TEXT",
                                           "-Xlinker", "__info_plist", "-Xlinker", "Sources/LiveDesktopMacBridge/Info.plist"])]),
        .executableTarget(name: "live-desktop-credentials", path: "Sources/LiveDesktopCredentials"),
    ]
)
