// Grafikkarten und NPUs des Rechners über DXCore – ohne ggml, ohne einen Rechenkern zu laden.
//
// Warum DXCore und nicht DXGI: DXGI kennt nur Grafikadapter; eine NPU (Intel „AI Boost“, AMD Ryzen AI, Qualcomm
// Hexagon) meldet sich nur über DXCore (D3D12 Generic ML ohne Grafik bzw. ab Windows 11 24H2 als Hardwaretyp NPU).
// Gebraucht wird das für die Empfehlung, welcher Rechenkern passt (accel/choose), und für die Anzeige.
//
// Threads: reentrant (COM-frei, DXCore braucht kein CoInitialize). Fehler: leere Liste, Grund im Protokoll.

#pragma once

#include <cstdint>
#include <string>
#include <vector>

namespace swbh::win {

inline constexpr std::uint32_t kVendorNvidia = 0x10DE;
inline constexpr std::uint32_t kVendorAmd = 0x1002;
inline constexpr std::uint32_t kVendorIntel = 0x8086;
inline constexpr std::uint32_t kVendorQualcomm = 0x5143;

struct Adapter {
    std::string description;          // Treiberbeschreibung, z. B. "NVIDIA GeForce RTX 4070 Ti"
    std::uint32_t vendor_id = 0;
    std::uint32_t device_id = 0;
    std::uint64_t dedicated_memory = 0;  // Bytes eigener Speicher (0 bei NPU/integriert üblich)
    bool integrated = false;          // teilt den Arbeitsspeicher (iGPU)
    bool npu = false;                 // Rechenbeschleuniger ohne Grafik
};

// Hardware-Adapter (keine Software-Renderer wie „Microsoft Basic Render Driver“), Grafik zuerst.
std::vector<Adapter> list_adapters();

// "NVIDIA", "AMD", "Intel", "Qualcomm" oder "0x…".
std::string vendor_name(std::uint32_t vendor_id);

}  // namespace swbh::win
