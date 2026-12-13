# Bundled Xt_loader binary

Source: https://github.com/Crest-IDE/Xt-Loader
Commit: f73e912a178941e593379f5b1958b45f4547f156

Built using `make -j4` with aarch64-linux-gnu-gcc-13, then stripped using `aarch64-linux-gnu-strip --strip-all build/libxt_loader.so`.
Both app binary copies contain the same static AArch64 ELF executable.

SHA-256: f990ad793fb66689f36acb9a99c73904b11ef7bf44434fcd199246267c616897

The app uses supported options -u, -l, -b, -w, and -E.
Android device execution must be verified separately; QEMU user mode does not exercise Android SELinux or native seccomp trapping.

Validation: build completed without compiler warnings; packaged --version and CLI parsing checked under qemu-aarch64. Shell syntax check passed. Full upstream suite was run under QEMU; it has failing checks and is not a clean validation. See /tmp/xt-loader-tests.log in the build workspace. APK compilation is blocked by missing Android SDK.
