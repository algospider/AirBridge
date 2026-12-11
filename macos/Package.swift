// swift-tools-version: 5.9
import PackageDescription

let package = Package(
    name: "AirBridgeMac",
    platforms: [.macOS(.v14)],
    products: [
        .executable(name: "AirBridgeApp", targets: ["AirBridgeMac"])
    ],
    targets: [
        .executableTarget(
            name: "AirBridgeMac",
            path: "Sources/AirBridgeMac"
        )
    ]
)
