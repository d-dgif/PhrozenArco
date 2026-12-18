#!/usr/bin/env python3
"""生成 assets/filaments.json —— 可从界面切换的耗材档

数据来源：MobileSlicer 包内的 Orca 耗材预设（Anker 通用系列，数值与桌面 Orca 一致），
以及 arco-mobile-slicer/config/filament 里的原厂 PLA 作为默认档。
"""
import json
import os
import zipfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
APK = os.path.join(os.path.dirname(ROOT), "MobileSlicer-0.1.4-beta.apk")
CFG = os.path.join(os.path.dirname(ROOT), "arco-mobile-slicer", "config", "filament")

WHITELIST = [
    "nozzle_temperature", "nozzle_temperature_initial_layer",
    "nozzle_temperature_range_low", "nozzle_temperature_range_high",
    "hot_plate_temp", "hot_plate_temp_initial_layer",
    "textured_plate_temp", "textured_plate_temp_initial_layer",
    "cool_plate_temp", "cool_plate_temp_initial_layer",
    "fan_min_speed", "fan_max_speed", "overhang_fan_speed", "overhang_fan_threshold",
    "fan_cooling_layer_time", "close_fan_the_first_x_layers", "full_fan_speed_layer",
    "slow_down_layer_time", "slow_down_min_speed", "slow_down_for_layer_cooling",
    "filament_flow_ratio", "filament_max_volumetric_speed", "filament_density",
    "filament_cost", "filament_type", "temperature_vitrification",
    "enable_overhang_bridge_fan", "reduce_fan_stop_start_freq",
    "support_material_interface_fan_speed",
]

PICKS = [
    ("anker_filament_anker_generic_pla_json.json", "pla", "PLA", "通用 PLA"),
    ("anker_filament_anker_generic_pla_silk_json.json", "pla_silk", "PLA Silk", "丝绸 PLA"),
    ("anker_filament_anker_generic_petg_json.json", "petg", "PETG", "通用 PETG"),
    ("anker_filament_anker_generic_abs_json.json", "abs", "ABS", "通用 ABS"),
    ("anker_filament_anker_generic_asa_json.json", "asa", "ASA", "通用 ASA"),
    ("anker_filament_anker_generic_tpu_json.json", "tpu", "TPU", "柔性 TPU"),
    ("anker_filament_anker_generic_pa_json.json", "pa", "PA", "尼龙 PA"),
    ("anker_filament_anker_generic_pc_json.json", "pc", "PC", "聚碳酸酯 PC"),
    ("anker_filament_anker_generic_pla_cf_json.json", "pla_cf", "PLA-CF", "碳纤 PLA"),
    ("anker_filament_anker_generic_petg_cf_json.json", "petg_cf", "PETG-CF", "碳纤 PETG"),
    ("anker_filament_anker_generic_pva_json.json", "pva", "PVA", "水溶支撑 PVA"),
]


def norm(v):
    if isinstance(v, list):
        if not v:
            return None
        v = v[0]
    if isinstance(v, bool):
        return "1" if v else "0"
    if isinstance(v, (int, float)):
        return str(v)
    return v


def main():
    z = zipfile.ZipFile(APK)
    out = []

    # 默认档：原厂 Generic PLA @Phrozen Arco 0.4
    base_file = [f for f in os.listdir(CFG) if f.endswith(".json")][0]
    base = json.load(open(os.path.join(CFG, base_file)))
    base_values = {}
    for k in WHITELIST:
        if k in base:
            v = norm(base[k])
            if v not in (None, ""):
                base_values[k] = [str(v)]
    out.append({
        "id": "arco_pla",
        "name": "Generic PLA @Phrozen Arco 0.4",
        "zh": "原厂 PLA（默认）",
        "values": base_values,
    })

    for fname, fid, name, zh in PICKS:
        path = "assets/orca-filaments/bundles/" + fname
        if path not in z.namelist():
            print("skip missing", fname)
            continue
        bundle = json.loads(z.read(path))
        raw = bundle.get("resolvedFilamentJson") or bundle.get("rawFilamentJson")
        src = json.loads(raw) if isinstance(raw, str) else raw
        values = {}
        for k in WHITELIST:
            v = norm(src.get(k))
            if v not in (None, ""):
                values[k] = [str(v)]
        # 用原厂 PLA 的值补上这批预设没写的项（尤其是纹理板温度）
        for k, v in base_values.items():
            values.setdefault(k, v)
        # 源预设里 cool/textured 板温常是照抄 PLA 的 55/35，与 hot_plate_temp 不一致；
        # 这台机器用纹理 PEI 板，统一以 hot_plate_temp 为准，避免界面上所有耗材都显示 55℃
        hot = values.get("hot_plate_temp")
        if hot:
            for k in ("hot_plate_temp", "hot_plate_temp_initial_layer",
                      "textured_plate_temp", "textured_plate_temp_initial_layer",
                      "cool_plate_temp", "cool_plate_temp_initial_layer"):
                values[k] = list(hot)
        out.append({"id": fid, "name": name, "zh": zh, "values": values})

    path = os.path.join(ROOT, "app", "src", "main", "assets", "filaments.json")
    with open(path, "w") as f:
        json.dump(out, f, ensure_ascii=False, separators=(",", ":"))
    print("wrote", path, len(out), "filaments")
    for e in out:
        print(" ", e["id"], e["zh"], e["values"].get("nozzle_temperature"),
              e["values"].get("hot_plate_temp"), e["values"].get("fan_max_speed"))


if __name__ == "__main__":
    main()
