{
  description = "Zuwwiks Downloader";
  inputs.nixpkgs.url = "github:NixOS/nixpkgs/90465a9eff07498f9617c2a97f2a048a421ea0e7";

  outputs = { self, nixpkgs }:
    let
      systems = [ "x86_64-linux" "aarch64-linux" ];
      eachSystem = nixpkgs.lib.genAttrs systems;
    in {
      packages = eachSystem (system:
        let
          pkgs = import nixpkgs { inherit system; };
          inherit (pkgs) lib;
          wheels = map (item: pkgs.fetchurl {
            inherit (item) url sha256;
            name = item.file;
          }) (builtins.fromJSON (builtins.readFile ./engines/wheels.json));
        in {
          default = pkgs.stdenv.mkDerivation {
            pname = "zuwwiks-downloader";
            version = "0.3.5";
            src = self;
            cargoDeps = pkgs.rustPlatform.importCargoLock { lockFile = ./Cargo.lock; };
            nativeBuildInputs = with pkgs; [
              cmake ninja rustc cargo rustPlatform.cargoSetupHook unzip qt6.wrapQtAppsHook
            ];
            buildInputs = with pkgs.qt6; [ qtbase qtdeclarative qtwayland ];
            cmakeDir = "../desktop";
            preConfigure = ''
              mkdir -p .engines/modules
              for wheel in ${lib.escapeShellArgs wheels}; do
                unzip -oq "$wheel" -d .engines/modules
              done
              export CARGO_NET_OFFLINE=true
            '';
            qtWrapperArgs = [
              "--prefix" "PATH" ":" (lib.makeBinPath [ pkgs.python3 pkgs.ffmpeg pkgs.nodejs ])
            ];
            meta.mainProgram = "zuwwiks-downloader";
          };
        });
    };
}
