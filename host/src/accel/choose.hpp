// Welcher Rechenkern geladen wird und was die App empfiehlt – reine Logik über Fakten, ohne DLLs.
//
// Rechenweg (Konfig „compute“):
// | Wert          | geladen                                     | Gerät                         |
// | auto          | CUDA, wenn installiert und NVIDIA-Karte da; sonst Vulkan | größte dedizierte GPU |
// | vulkan        | Vulkan (im Setup)                           | größte dedizierte GPU         |
// | cuda          | CUDA (Komponente)                           | größte NVIDIA-GPU             |
// | openvino-npu  | OpenVINO mit GGML_OPENVINO_DEVICE=NPU       | NPU (Intel Core Ultra)        |
// | openvino-gpu  | OpenVINO mit GGML_OPENVINO_DEVICE=GPU       | Intel-Grafik, auch integriert |
// | sycl          | SYCL (Komponente)                           | Intel Arc/Xe, auch integriert |
// | rocm          | ROCm (Komponente + AMD HIP SDK)             | AMD Radeon                    |
// Fehlt die gewählte Komponente, gilt Vulkan mit Hinweis; scheitert ihr Laden, fällt der Controller ebenfalls auf
// Vulkan zurück. „auto“ nimmt nie NPU, iGPU, SYCL oder ROCm: Die GPU-Pflicht der App (Gedaechtnis: nur dedizierte GPU)
// bleibt die Vorgabe, langsamere Wege nur auf ausdrücklichen Wunsch (Betreiber 2026-10-14: „NPU, AMD, Intel“).
//
// Threads: reentrant. Fehler: keine.

#pragma once

#include "accel/runtime.hpp"
#include "components/store.hpp"
#include "win/adapters.hpp"

#include <optional>
#include <string>
#include <string_view>
#include <vector>

namespace swbh::accel {

enum class Preference { Auto, Vulkan, Cuda, OpenVinoNpu, OpenVinoGpu, Sycl, Rocm };

inline constexpr std::string_view kPreferenceKeys[] = {"auto",         "vulkan", "cuda", "openvino-npu",
                                                       "openvino-gpu", "sycl",   "rocm"};

std::optional<Preference> preference_from_key(std::string_view key);
std::string_view preference_key(Preference p);
// Anzeigename, z. B. "NPU (Intel OpenVINO)".
std::string preference_title(Preference p);

struct Facts {
    std::vector<win::Adapter> adapters;
    // Zustand je Komponente (Kennung → Zustand); fehlt eine Kennung, gilt sie als nicht installiert.
    std::vector<std::pair<std::string, components::State>> components;
    bool hip_sdk = false;

    bool installed(std::string_view id) const;
    bool has_vendor_gpu(std::uint32_t vendor, bool dedicated_only) const;
    bool has_npu() const;
};

struct Plan {
    Backend backend = Backend::Vulkan;
    std::string component;        // Kennung der zu ladenden Komponente; leer = Vulkan aus dem Setup
    std::string openvino_device;  // "NPU" | "GPU" bei OpenVINO
    bool allow_integrated = false;
    std::vector<std::string> notes;  // deutsch, einmal anzeigen bzw. protokollieren
};

Plan choose(Preference pref, const Facts& facts);

// Empfehlungen für die Einstellungsseite (deutsch), je erkanntem Gerät höchstens eine Zeile.
std::vector<std::string> recommendations(const Facts& facts);

}  // namespace swbh::accel
