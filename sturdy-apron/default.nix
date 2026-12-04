# Builds the native libraries of sturdy-apron with the nixpkgs revision pinned in ../flake.lock:
#
#   nix-build sturdy-apron -o sturdy-apron/result
#
# sbt runs this before compiling sturdy_apron (see project/Apron.scala). Unlike `nix build .#numerical-analysis-libraries`
# it does not copy the whole repository (including submodules) into the nix store.
let
  lock = builtins.fromJSON (builtins.readFile ../flake.lock);
  nixpkgs = lock.nodes.${lock.nodes.root.inputs.nixpkgs}.locked;
  src = builtins.fetchTarball {
    url = "https://github.com/${nixpkgs.owner}/${nixpkgs.repo}/archive/${nixpkgs.rev}.tar.gz";
    sha256 = nixpkgs.narHash;
  };
  pkgs = import src { config = {}; overlays = []; };
in
import ./libraries.nix { inherit pkgs; }
