"""Punto de entrada para el ejecutable empaquetado NexusIA-Windows.exe (PyInstaller)."""

from nexus_bridge.desktop_gui import launch_desktop_or_bridge

if __name__ == "__main__":
    launch_desktop_or_bridge()
