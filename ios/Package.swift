// swift-tools-version: 5.9
import PackageDescription

let package = Package(
    name: "PriceDexApp",
    platforms: [.iOS(.v17)],
    products: [
        .library(name: "PriceDexApp", targets: ["PriceDexApp"]),
    ],
    targets: [
        .binaryTarget(
            name: "PriceDexCoreFFI",
            path: "Frameworks/PriceDexCoreFFI.xcframework"
        ),
        .target(
            name: "PriceDexApp",
            dependencies: ["PriceDexCoreFFI"],
            path: "PriceDexApp"
        ),
    ]
)
