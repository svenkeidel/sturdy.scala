sturdy-apron calls the native [Apron](https://antoinemine.github.io/Apron/doc/) library via JNI.
The native libraries are built from source with the nix package manager (https://nixos.org/download/).
On Mac use the Determinate Nix installer (https://zero-to-nix.com/concepts/nix-installer/).

## Building with sbt

sbt builds the libraries automatically before compiling `sturdy_apron` (see `project/Apron.scala`).
It runs
```
nix-build sturdy-apron -o sturdy-apron/result
```
which pins nixpkgs to the revision in `flake.lock` and is a no-op when the libraries are up to date.
The first build takes a few minutes.
sbt then copies the shared libraries into the root of the repository, which `.jvmopts` puts on the `java.library.path`.

The build can also be triggered explicitly:
```
sbt sturdy_apron/buildApron          # build the libraries with nix
sbt sturdy_apron/copyApronBinaries   # build them and copy them into the root of the repository
```

Where the libraries come from:
1. the directory in the environment variable `STURDY_APRON_LIB`, if it is set,
2. otherwise the nix build, if nix is installed,
3. otherwise the prebuilt binaries in `sturdy-apron/lib_extra/<os>-<arch>`.

## Building with nix flakes

The same libraries are the flake output `numerical-analysis-libraries`.
Enable nix flakes by adding the following to `~/.config/nix/nix.conf`
```
experimental-features = nix-command flakes
```
and build them with
```
nix build .#numerical-analysis-libraries
```

## Running outside of sbt

To run the tests outside of sbt (e.g., in IntelliJ), add the libraries to the java library path:
```
java -Djava.library.path=$ProjectFileDir$/sturdy-apron/result/lib ...
```
