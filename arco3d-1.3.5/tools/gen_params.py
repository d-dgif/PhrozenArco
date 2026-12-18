#!/usr/bin/env python3
"""生成 App 用的参数表 assets/params.json

数据来源：
  arco-mobile-slicer/config/{printer,process,filament}/*.json   —— 用来判断每个键属于哪一组
  arco-slice-android/app/src/main/assets/engine/*.json          —— 用来取默认值

输出的每一项：
  {k: 键名, g: 分组 id, t: 类型(bool/int/float/percent/enum/str), d: 默认值,
   l: 中文名(可能为空), o: 枚举候选, u: 单位}
"""
import json
import glob
import os
import re

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
CFG = os.path.join(os.path.dirname(ROOT), "arco-mobile-slicer", "config")
ENGINE = os.path.join(ROOT, "app", "src", "main", "assets", "engine")

SKIP = {
    "from", "name", "inherits", "printer_settings_id", "print_settings_id",
    "filament_settings_id", "physical_printer_settings_id", "compatible_printers",
    "compatible_printers_condition", "compatible_prints", "compatible_prints_condition",
    "printer_notes", "host_type", "print_host", "printhost_apikey", "printhost_cafile",
    "printhost_port", "printhost_ssl_ignore_revoke", "bbl_use_printhost",
    "printhost_authorization_type", "printhost_user", "printhost_password",
    "print_host_webui", "printer_model", "printer_variant", "default_filament_profile",
    "default_print_profile", "thumbnail_size", "binary_gcode",
}

# 这些是长 G-code 脚本，界面上直接改容易把机器搞坏，先不给编辑入口
def is_gcode_key(k: str) -> bool:
    return k.endswith("_gcode") or k.endswith("_gcode_2")

LABELS = {
    # ---- 层与精度 ----
    "layer_height": "层高", "initial_layer_print_height": "首层层高",
    "adaptive_layer_height": "自适应层高", "raft_layers": "底座层数",
    "xy_hole_compensation": "孔洞补偿", "xy_contour_compensation": "轮廓补偿",
    "elefant_foot_compensation": "象脚补偿", "elefant_foot_compensation_layers": "象脚补偿层数",
    "precise_outer_wall": "外墙精确尺寸", "precise_z_height": "精确 Z 高度",
    "slice_closing_radius": "切片闭合半径", "resolution": "曲线分辨率",
    "gcode_resolution": "G-code 分辨率", "arc_fitting": "圆弧拟合",
    # ---- 墙与壳 ----
    "wall_loops": "墙层数", "wall_generator": "墙生成器",
    "wall_transition_angle": "墙过渡角", "wall_transition_filter_deviation": "墙过渡过滤偏差",
    "wall_transition_length": "墙过渡长度", "wall_distribution_count": "墙分布计数",
    "min_feature_size": "最小特征尺寸", "min_bead_width": "最小线宽",
    "detect_thin_wall": "检测薄壁", "detect_overhang_wall": "检测悬垂墙",
    "top_shell_layers": "顶部实心层数", "top_shell_thickness": "顶部实心厚度",
    "bottom_shell_layers": "底部实心层数", "bottom_shell_thickness": "底部实心厚度",
    "alternate_extra_wall": "交替额外墙", "only_one_wall_top": "顶层只打一圈墙",
    "only_one_wall_first_layer": "首层只打一圈墙",
    # ---- 填充 ----
    "sparse_infill_density": "填充密度", "sparse_infill_pattern": "填充图案",
    "sparse_infill_anchor": "填充锚点", "sparse_infill_anchor_max": "填充锚点上限",
    "sparse_infill_line_width": "填充线宽", "sparse_infill_speed": "填充速度",
    "internal_solid_infill_pattern": "内部实心图案",
    "internal_solid_infill_line_width": "内部实心线宽",
    "internal_solid_infill_speed": "内部实心速度",
    "top_surface_pattern": "顶面图案", "bottom_surface_pattern": "底面图案",
    "top_surface_density": "顶面密度", "bottom_surface_density": "底面密度",
    "top_surface_line_width": "顶面线宽", "bottom_surface_line_width": "底面线宽",
    "top_surface_speed": "顶面速度", "bottom_surface_speed": "底面速度",
    "infill_direction": "填充方向", "infill_anchor": "填充锚点长度",
    "fill_multiline": "填充多线", "solid_infill_direction": "实心填充方向",
    "infill_shift_step": "填充错位步长", "infill_wall_overlap": "填充与墙重叠",
    "bridge_density": "桥接密度", "bridge_angle": "桥接角度", "bridge_flow": "桥接流量",
    "bridge_speed": "桥接速度", "bridge_no_support": "桥接不加支撑",
    "thick_bridges": "厚桥接", "internal_bridge_support_thickness": "内桥支撑厚度",
    # ---- 支撑 ----
    "enable_support": "启用支撑", "support_type": "支撑类型",
    "support_style": "支撑样式", "support_threshold_angle": "支撑触发角",
    "support_base_pattern": "支撑底座图案", "support_base_pattern_spacing": "支撑底座间距",
    "support_interface_top_layers": "支撑顶界面层数",
    "support_interface_bottom_layers": "支撑底界面层数",
    "support_interface_pattern": "支撑界面图案",
    "support_interface_spacing": "支撑界面间距",
    "support_interface_speed": "支撑界面速度",
    "support_object_xy_distance": "支撑与模型 XY 距离",
    "support_object_first_layer_gap": "支撑首层间隙",
    "support_top_z_distance": "支撑顶部 Z 距离",
    "support_bottom_z_distance": "支撑底部 Z 距离",
    "support_line_width": "支撑线宽", "support_speed": "支撑速度",
    "support_angle": "支撑角度", "support_expansion": "支撑扩张",
    "tree_support_branch_angle": "树状分支角度",
    "tree_support_branch_diameter": "树状分支直径",
    "tree_support_branch_distance": "树状分支间距",
    "tree_support_wall_count": "树状支撑墙数",
    "tree_support_tip_diameter": "树状支撑尖端直径",
    "tree_support_angle_slow": "树状慢速角度",
    "support_critical_regions_only": "只支撑关键区域",
    "support_remove_small_overhang": "移除小悬垂支撑",
    "enforce_support_layers": "强制支撑层数",
    # ---- 速度 ----
    "outer_wall_speed": "外墙速度", "inner_wall_speed": "内墙速度",
    "initial_layer_speed": "首层速度", "initial_layer_infill_speed": "首层填充速度",
    "travel_speed": "空驶速度", "travel_speed_z": "Z 空驶速度",
    "default_speed": "默认速度", "gap_fill_speed": "缝隙填充速度",
    "small_perimeter_speed": "小周长速度", "small_perimeter_threshold": "小周长阈值",
    "slow_down_layers": "降速层数", "slow_down_for_layer_cooling": "层冷却降速",
    "slow_down_min_speed": "降速下限", "overhang_speed": "悬垂速度",
    # ---- 加速度与抖动 ----
    "default_acceleration": "默认加速度", "outer_wall_acceleration": "外墙加速度",
    "inner_wall_acceleration": "内墙加速度", "initial_layer_acceleration": "首层加速度",
    "travel_acceleration": "空驶加速度", "top_surface_acceleration": "顶面加速度",
    "bridge_acceleration": "桥接加速度", "default_jerk": "默认 Jerk",
    "outer_wall_jerk": "外墙 Jerk", "inner_wall_jerk": "内墙 Jerk",
    "infill_jerk": "填充 Jerk", "travel_jerk": "空驶 Jerk",
    "initial_layer_jerk": "首层 Jerk", "top_surface_jerk": "顶面 Jerk",
    "accel_to_decel_enable": "启用加减速", "accel_to_decel_factor": "加减速系数",
    "jerk_limit": "Jerk 上限", "default_junction_deviation": "拐角偏差",
    # ---- 接缝与表面 ----
    "seam_position": "接缝位置", "seam_placement": "接缝对齐",
    "staggered_inner_seams": "内墙错位接缝", "wipe_speed": "回抽擦拭速度",
    "ironing_type": "熨烫模式", "ironing_flow": "熨烫流量",
    "ironing_spacing": "熨烫间距", "ironing_speed": "熨烫速度",
    "ironing_angle": "熨烫方向", "fuzzy_skin": "模糊皮肤",
    "fuzzy_skin_thickness": "模糊皮肤厚度", "fuzzy_skin_point_distance": "模糊皮肤点距",
    "fuzzy_skin_first_layer": "首层模糊皮肤",
    "gcode_label_objects": "G-code 标注对象", "reduce_crossing_wall": "减少跨墙",
    "max_travel_detour_distance": "最大绕行距离",
    "avoid_crossing_perimeters_max_detour": "避免跨墙最大绕行",
    "wall_sequence": "墙打印顺序", "small_area_infill_flow_compensation": "小面积流量补偿",
    # ---- 裙边 / 附着 ----
    "brim_type": "裙边类型", "brim_width": "裙边宽度",
    "brim_object_gap": "裙边与模型间隙", "brim_ears_max_angle": "裙边耳朵最大角",
    "brim_ears_detection_length": "裙边耳朵检测长度", "brim_flow_ratio": "裙边流量",
    "skirt_loops": "底座裙边圈数", "skirt_height": "裙边高度",
    "skirt_distance": "裙边距离", "skirt_speed": "裙边速度",
    "draft_shield": "防风罩", "prime_tower_width": "擦料塔宽度",
    "prime_tower_brim_width": "擦料塔裙边", "prime_volume": "擦料体积",
    "enable_prime_tower": "启用擦料塔", "wipe_tower_rotation_angle": "擦料塔旋转角",
    # ---- 冷却 / 特殊 ----
    "fan_max_speed": "风扇最高转速", "fan_min_speed": "风扇最低转速",
    "overhang_fan_speed": "悬垂风扇转速", "overhang_fan_threshold": "悬垂风扇阈值",
    "slow_down_layer_time": "单层最短时间", "full_fan_speed_layer": "满速风扇层",
    "close_fan_the_first_x_layers": "首 N 层关风扇",
    "chamber_temperature": "腔体温度", "activate_chamber_temp_control": "启用腔体控温",
    "nozzle_temperature": "喷嘴温度", "nozzle_temperature_initial_layer": "首层喷嘴温度",
    "nozzle_temperature_range_low": "喷嘴温度下限",
    "nozzle_temperature_range_high": "喷嘴温度上限",
    "hot_plate_temp": "热床温度(PEI)", "hot_plate_temp_initial_layer": "首层热床温度",
    "textured_plate_temp": "纹理板温度", "textured_plate_temp_initial_layer": "纹理板首层温度",
    "flow_ratio": "流量比例", "pressure_advance": "压力提前",
    "spiral_mode": "花瓶模式", "spiral_mode_smooth": "花瓶模式平滑",
    "spiral_mode_max_xy_smoothing": "花瓶最大平滑量",
    "print_sequence": "打印顺序", "print_flow_ratio": "整体流量比例",
    "standby_temperature_delta": "待机降温", "ooze_prevention": "防渗料",
    "retraction_length": "回抽长度", "retraction_speed": "回抽速度",
    "retract_length": "回抽长度", "retract_speed": "回抽速度",
    "z_hop": "Z 抬升", "z_hop_types": "Z 抬升类型",
    "machine_max_acceleration_x": "机器 X 最大加速度",
    "machine_max_acceleration_y": "机器 Y 最大加速度",
    "machine_max_acceleration_z": "机器 Z 最大加速度",
    "machine_max_acceleration_e": "机器挤出最大加速度",
    "machine_max_feedrate_x": "机器 X 最大速度",
    "machine_max_feedrate_y": "机器 Y 最大速度",
    "machine_max_feedrate_z": "机器 Z 最大速度",
    "machine_max_feedrate_e": "机器挤出最大速度",
    "input_shaping_xi_freq": "输入整形 X 频率",
    "input_shaping_yi_freq": "输入整形 Y 频率",
    "printer_structure": "打印机结构",
    "gcode_flavor": "G-code 风格",
    "nozzle_diameter": "喷嘴直径",
    "printable_height": "可打印高度",
    "printable_area": "可打印区域",
    "auxiliary_fan": "辅助风扇",
}

ENUMS = {
    "sparse_infill_pattern": ["grid", "lines", "triangles", "tri-hexagon", "cubic", "adaptive_cubic",
                              "gyroid", "honeycomb", "3dhoneycomb", "lightning", "concentric", "zig-zag",
                              "cross-hatch", "lateral", "alignedrectilinear", "rectilinear", "monotonic",
                              "monotonicline", "supportcubic", "crosszag", "zigzag"],
    "internal_solid_infill_pattern": ["monotonic", "monotonicline", "rectilinear", "concentric",
                                      "zig-zag", "cross-hatch", "alignedrectilinear", "lateral"],
    "top_surface_pattern": ["monotonic", "monotonicline", "rectilinear", "concentric", "zig-zag",
                            "cross-hatch", "alignedrectilinear", "lateral"],
    "bottom_surface_pattern": ["monotonic", "monotonicline", "rectilinear", "concentric", "zig-zag",
                               "cross-hatch", "alignedrectilinear", "lateral"],
    "brim_type": ["auto_brim", "outer_only", "inner_only", "outer_and_inner", "no_brim"],
    "seam_position": ["aligned", "nearest", "back", "random"],
    "seam_placement": ["aligned", "nearest", "back", "random"],
    "wall_generator": ["classic", "arachne"],
    "wall_sequence": ["inner wall/outer wall", "inner-outer-inner wall", "outer wall/inner wall"],
    "support_type": ["normal(auto)", "tree(auto)", "normal(manual)", "tree(manual)"],
    "support_style": ["default", "grid", "snug", "organic", "tree_slim", "tree_hybrid"],
    "support_base_pattern": ["default", "rectilinear", "concentric", "honeycomb", "lightning",
                              "rectilinear-grid", "none"],
    "support_interface_pattern": ["auto", "rectilinear", "concentric", "grid", "honeycomb", "none"],
    "ironing_type": ["no ironing", "top", "topmost", "solid"],
    "fuzzy_skin": ["none", "external", "all", "all_solid"],
    "draft_shield": ["disabled", "enabled", "auto"],
    "print_sequence": ["by layer", "by object"],
    "gcode_flavor": ["klipper", "marlin", "marlin2", "reprapfirmware", "smoothie", "griffin", "makerware", "sailfish", "mach3", "no-extrusion"],
    "z_hop_types": ["Auto Lift", "Normal Lift", "Slope Lift", "Spiral Lift", "None"],
    "curr_bed_type": ["Textured PEI Plate", "Cool Plate", "Engineering Plate", "High Temp Plate",
                       "Smooth PEI Plate"],
    "counterbore_hole_bridging": ["none", "partially", "full"],
    "tree_support_branch_diameter_angle": [],
    "printer_structure": ["i3", "corexy", "other"],
    "input_shaping_type": ["none", "mzv", "ei", "2hump_ei", "3hump_ei"],
}

GROUPS = [
    ("quality", "质量与精度"),
    ("shell", "墙与壳"),
    ("infill", "填充"),
    ("support", "支撑"),
    ("speed", "速度"),
    ("accel", "加速度/Jerk"),
    ("seam", "接缝与表面"),
    ("adhesion", "裙边/附着"),
    ("cool", "冷却与温控"),
    ("machine", "机器"),
    ("filament", "耗材"),
    ("misc", "其它"),
]

GROUP_RULES = [
    ("quality", r"^(layer_height|initial_layer_print_height|adaptive_layer_height|resolution|gcode_resolution|slice_closing_radius|xy_|elefant_|precise_|raft_|arc_fitting|z_offset|seam_gap)"),
    ("shell", r"^(wall_|top_shell|bottom_shell|alternate_extra_wall|only_one_wall|detect_thin_wall|detect_overhang_wall|min_feature_size|min_bead_width|min_width|internal_bridge_support)"),
    ("infill", r"^(sparse_infill|internal_solid|top_surface|bottom_surface|fill_|infill_|solid_infill|bridge_|thick_bridges|dont_filter_internal_bridges|detect_narrow)"),
    ("support", r"^(support_|tree_support|enable_support|raft_|independent_support)"),
    ("speed", r"(_speed$|^speed|slow_down|small_perimeter|gap_fill_speed|overhang_speed)"),
    ("accel", r"(accel|jerk|junction_deviation)"),
    ("seam", r"^(seam|wipe_speed|ironing|fuzzy_|reduce_crossing_wall|max_travel_detour|avoid_crossing|wall_sequence|small_area_infill|staggered)"),
    ("adhesion", r"^(brim|skirt|draft_shield|prime_tower|prime_volume|enable_prime_tower|wipe_tower)"),
    ("cool", r"(fan_speed|fan_|chamber|nozzle_temperature|_plate_temp|bed_temperature|temperature|standby_temperature|ooze|retract|z_hop|layer_time|cooling)"),
]


def group_of(k: str, in_printer: bool, in_process: bool, in_filament: bool) -> str:
    for gid, pat in GROUP_RULES:
        if re.search(pat, k):
            return gid
    if in_filament and not in_process:
        return "filament"
    if in_printer and not in_process:
        return "machine"
    if in_process:
        return "misc"
    if in_printer:
        return "machine"
    return "misc"


def typename(v, k):
    if k in ENUMS and ENUMS[k]:
        return "enum"
    if isinstance(v, list):
        return "list"
    s = str(v)
    if s in ("0", "1"):
        return "bool"
    if s.endswith("%"):
        return "percent"
    try:
        float(s)
        return "float" if ("." in s or k in FLOAT_HINT) else "int"
    except ValueError:
        return "str"


FLOAT_HINT = {"bridge_flow", "flow_ratio", "z_offset", "elefant_foot_compensation",
              "pressure_advance", "infill_wall_overlap", "skirt_distance", "support_expansion"}


def main():
    printer = json.load(open(glob.glob(os.path.join(CFG, "printer", "*.json"))[0]))
    process = json.load(open(os.path.join(CFG, "process", "0.20mm Fast @Phrozen Arco 0.4 nozzle.json")))
    filament = json.load(open(glob.glob(os.path.join(CFG, "filament", "*.json"))[0]))
    base = json.load(open(os.path.join(ENGINE, "0.20mm Fast @Phrozen Arco 0.4 nozzle.json")))

    items = []
    for k, v in base.items():
        if k in SKIP or is_gcode_key(k):
            continue
        g = group_of(k, k in printer, k in process, k in filament)
        t = typename(v, k)
        d = v if isinstance(v, str) else ("" if v is None else str(v))
        label = LABELS.get(k, "")
        e = {"k": k, "g": g, "t": t, "d": d}
        if label:
            e["l"] = label
        if t == "enum":
            e["o"] = ENUMS[k]
        items.append(e)

    out = {"groups": [{"id": i, "name": n} for i, n in GROUPS], "items": items}
    path = os.path.join(ROOT, "app", "src", "main", "assets", "params.json")
    with open(path, "w") as f:
        json.dump(out, f, ensure_ascii=False, separators=(",", ":"))
    print("wrote", path, len(items), "items")

    from collections import Counter
    print(Counter(i["g"] for i in items))
    print("labeled", sum(1 for i in items if "l" in i))


if __name__ == "__main__":
    main()
