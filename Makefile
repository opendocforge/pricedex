.PHONY: test check build server catalog import-catalog bindgen-kotlin bindgen-swift bindgen android-libs ios-xcframework ios-project

test:
	cargo test --workspace

check:
	cargo check --workspace

build:
	cargo build --workspace

server:
	PRICEDEX_ALLOW_MEMORY_ACCOUNTS=1 cargo run -p pricedex-server

# Catalogue embarqué dans les apps (branche « catalogue », version décrite par catalog/catalog.lock).
catalog:
	scripts/fetch-catalog.sh

import-catalog:
	cargo run -p pricedex-importer -- --output pricedex-catalog.db --sets sv03.5,sv08.5 --fetch-details

bindgen-kotlin:
	cargo build -p pricedex-ffi
	cargo run -p pricedex-ffi --bin uniffi-bindgen -- generate \
		--library target/debug/libpricedex_ffi.so \
		--language kotlin \
		--out-dir android/app/src/main/java

bindgen-swift:
	cargo build -p pricedex-ffi
	cargo run -p pricedex-ffi --bin uniffi-bindgen -- generate \
		--library target/debug/libpricedex_ffi.so \
		--language swift \
		--out-dir ios/PriceDexApp/Generated

bindgen: bindgen-kotlin bindgen-swift

# Requires cargo-ndk + Android NDK + targets:
# rustup target add aarch64-linux-android armv7-linux-androideabi x86_64-linux-android
android-libs:
	cargo ndk -t arm64-v8a -t armeabi-v7a -t x86_64 -o android/app/src/main/jniLibs \
		build --release -p pricedex-ffi

# Requires macOS + Xcode + targets:
# rustup target add aarch64-apple-ios aarch64-apple-ios-sim x86_64-apple-ios
# Même version minimale qu'`ios/project.yml` : sans elle, le SQLite embarqué (C) est
# compilé pour la version du SDK et l'app pourrait planter sur un iOS plus ancien.
ios-xcframework: export IPHONEOS_DEPLOYMENT_TARGET = 17.0
ios-xcframework:
	cargo build --release -p pricedex-ffi --target aarch64-apple-ios
	cargo build --release -p pricedex-ffi --target aarch64-apple-ios-sim
	# Le XCFramework expose le module C `pricedex_ffiFFI` : en-tête + module.modulemap.
	rm -rf ios/Frameworks/Headers ios/Frameworks/PriceDexCoreFFI.xcframework
	mkdir -p ios/Frameworks/Headers
	cp ios/PriceDexApp/Generated/pricedex_ffiFFI.h ios/Frameworks/Headers/
	cp ios/PriceDexApp/Generated/pricedex_ffiFFI.modulemap ios/Frameworks/Headers/module.modulemap
	xcodebuild -create-xcframework \
		-library target/aarch64-apple-ios/release/libpricedex_ffi.a -headers ios/Frameworks/Headers \
		-library target/aarch64-apple-ios-sim/release/libpricedex_ffi.a -headers ios/Frameworks/Headers \
		-output ios/Frameworks/PriceDexCoreFFI.xcframework

# Projet Xcode (app + widget) à partir de ios/project.yml ; nécessite `brew install xcodegen`.
ios-project: ios-xcframework
	cd ios && xcodegen generate
