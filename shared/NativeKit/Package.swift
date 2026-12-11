// swift-tools-version: 5.9
import PackageDescription
let package = Package(name: "ConnectNativeKit", platforms: [.macOS(.v13)], products: [.library(name: "ConnectNativeKit", targets: ["ConnectNativeKit"])], targets: [.target(name: "ConnectNativeKit")])
