{
  description = "anvil development environment";

  inputs = {
    nixpkgs.url = "github:NixOS/nixpkgs/nixos-unstable";
  };

  outputs =
    { nixpkgs, ... }:
    let
      systems = [
        "x86_64-linux"
        "aarch64-linux"
        "aarch64-darwin"
        "x86_64-darwin"
      ];
      forAllSystems = nixpkgs.lib.genAttrs systems;
    in
    {
      devShells = forAllSystems (
        system:
        let
          pkgs = nixpkgs.legacyPackages.${system};
          isLinux = pkgs.stdenv.hostPlatform.isLinux;
          mesaArch = if system == "x86_64-linux" then "x86_64" else "aarch64";
          linuxClientLibs = pkgs.lib.optionals isLinux [
            pkgs.stdenv.cc.cc.lib
            pkgs.libglvnd
            pkgs.mesa
            pkgs.vulkan-loader
            pkgs.libdrm
            pkgs.wayland
            pkgs.libxkbcommon
            pkgs.libx11
            pkgs.libxext
            pkgs.libxcursor
            pkgs.libxrandr
            pkgs.libxi
            pkgs.libxfixes
            pkgs.libxscrnsaver
            pkgs.libxtst
            pkgs.libxcb
            pkgs.alsa-lib
            pkgs.libpulseaudio
            pkgs.pipewire
            pkgs.systemdLibs
            pkgs.dbus.lib
          ];
        in
        {
          default = pkgs.mkShell (
            {
              packages = [
                pkgs.zig_0_16
                pkgs.jdk25_headless
                pkgs.python3
                pkgs.file
                pkgs.unzip
              ]
              ++ pkgs.lib.optionals isLinux [
                pkgs.westonLite
                pkgs.xvfb-run
                pkgs.mesa-demos
                pkgs.vulkan-tools
              ];
              JAVA_HOME = "${pkgs.jdk25_headless}";
            }
            // pkgs.lib.optionalAttrs isLinux {
              LD_LIBRARY_PATH = pkgs.lib.makeLibraryPath linuxClientLibs;
              LIBGL_DRIVERS_PATH = "${pkgs.mesa}/lib/dri";
              GBM_BACKENDS_PATH = "${pkgs.mesa}/lib/gbm";
              __GLX_VENDOR_LIBRARY_NAME = "mesa";
              __EGL_VENDOR_LIBRARY_FILENAMES = "${pkgs.mesa}/share/glvnd/egl_vendor.d/50_mesa.json";
              VK_DRIVER_FILES =
                if system == "x86_64-linux" then
                  "${pkgs.mesa}/share/vulkan/icd.d/intel_icd.x86_64.json:${pkgs.mesa}/share/vulkan/icd.d/lvp_icd.x86_64.json"
                else
                  "${pkgs.mesa}/share/vulkan/icd.d/lvp_icd.${mesaArch}.json";
            }
          );
        }
      );
    };
}
