#!/usr/bin/env python3
"""把摊平的 Orca 配置（打印机 + 工艺 + 耗材）合并成引擎可直接吃的一份 JSON。

用法：
    python3 tools/gen_engine_configs.py
读取 arco-mobile-slicer/config 下的三份配置，输出到
app/src/main/assets/engine/<工艺档 id>.json
"""
import json
import os
import pathlib

ROOT = pathlib.Path(__file__).resolve().parent.parent
SRC = ROOT.parent / "arco-mobile-slicer" / "config"
OUT = ROOT / "app" / "src" / "main" / "assets" / "engine"
PRESETS = ROOT / "app" / "src" / "main" / "assets" / "presets.json"

PRINTER = SRC / "printer" / "Arco 1 (0.4).json"
FILAMENT = SRC / "filament" / "Generic PLA @Phrozen Arco 0.4 nozzle.json"

# 这些键只是预设管理用的元数据，塞给引擎没有意义
DROP = {"inherits", "instantiation", "renamed_from"}


def load(path):
    with open(path, encoding="utf-8") as f:
        return {k: v for k, v in json.load(f).items() if k not in DROP}


def main():
    OUT.mkdir(parents=True, exist_ok=True)
    printer = load(PRINTER)
    filament = load(FILAMENT)
    presets = json.load(open(PRESETS, encoding="utf-8"))

    for p in presets:
        name = p["id"]
        process = load(SRC / "process" / name)
        merged = {}
        merged.update(printer)
        merged.update(process)
        merged.update(filament)  # 耗材最后覆盖，温度/流量以耗材为准
        # 与 Orca 内部一致：告诉配置解析器这来自系统预设
        merged["from"] = "system"
        merged["printer_settings_id"] = "Arco 1 (0.4)"
        merged["print_settings_id"] = name.replace(".json", "")
        merged["filament_settings_id"] = "Generic PLA @Phrozen Arco 0.4 nozzle"
        # 内核封装（liborca_engine.so）另有一套机器尺寸键：
        # 缺 max_height_mm 时按 100mm 判超界（printable volume exceeded, z<=100），
        # 所以显式写上 300×300×300
        merged["bed_size"] = "300x300"
        merged["max_height_mm"] = 300
        merged["printable_height"] = 300
        merged["default_bed_type"] = "Textured PEI Plate"
        merged["curr_bed_type"] = "Textured PEI Plate"
        out = OUT / name
        with open(out, "w", encoding="utf-8") as f:
            json.dump(merged, f, ensure_ascii=False, separators=(",", ":"))
        print(f"{out.name}: {len(merged)} keys, layer_height={merged.get('layer_height')}")

    print(f"\n生成 {len(presets)} 份，共 {sum(f.stat().st_size for f in OUT.glob('*.json'))/1024:.0f} KB")


if __name__ == "__main__":
    main()
