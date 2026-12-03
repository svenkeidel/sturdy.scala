# The native libraries of sturdy-apron. Used by flake.nix (numerical-analysis-libraries) and by default.nix.
{ pkgs }:

pkgs.buildEnv {
  name = "numerical-analysis-libraries";
  paths = [
    (pkgs.callPackage ./apron.nix {})
    # elina doesn't build on mac
    (pkgs.callPackage ./fenv.nix {})
  ];
}
