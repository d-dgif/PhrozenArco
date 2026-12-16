#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""按 Orca 的标签页 / 分组 / 顺序重新生成 assets/params.json，并把参数名翻成中文。

数据来源：
  /tmp/pc_main.cpp, /tmp/pc.cpp        —— Orca 源码 PrintConfig.cpp：键 → 英文名、类型、枚举候选、类别
  /tmp/tab_main.cpp, /tmp/tab.cpp      —— Orca 源码 GUI/Tab.cpp：标签页/分组/控件顺序
  /tmp/orca/220/.../zh_CN/OrcaSlicer.mo —— 官方中文翻译
  assets/engine/*.json                 —— 这台机器的默认值
旧 params.json 保留原有类型/默认值/枚举，只重排 + 补中文。
"""
import json
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
ASSETS = os.path.join(ROOT, "app", "src", "main", "assets")

CPP = ["/tmp/pc_main.cpp", "/tmp/pc.cpp"]
TAB = ["/tmp/tab_main.cpp", "/tmp/tab.cpp"]
MO = "/tmp/orca/220/squashfs-root/resources/i18n/zh_CN/OrcaSlicer.mo"


DROP = {
    "from", "name", "inherits", "type", "version", "setting_id",
    "printer_plugin_config_overrides", "extruder_variant_list", "printer_agent",
    "flashforge_serial_number", "farthest_point_timelapse", "imex_viz_theme",
    "imex_mode_names", "imex_mode_gcodes", "imex_mode_active_tools",
    "physical_extruder_map", "is_imex",
}

# Orca 源码里没写中文、或官方 .mo 漏翻的，这里补齐（术语沿用 Orca 中文界面）
MANUAL = {
    "line_width": "默认线宽", "initial_layer_line_width": "首层线宽",
    "initial_layer_print_height": "首层层高",
    "role_based_wipe_speed": "按角色擦拭速度", "ironing_type": "熨烫类型",
    "ironing_angle": "熨烫角度偏移", "reduce_crossing_wall": "避免跨越外墙",
    "max_travel_detour_distance": "最大绕行距离", "bridge_density": "外部桥接密度",
    "thick_bridges": "厚桥接", "dont_filter_internal_bridges": "不过滤内部小桥接",
    "detect_overhang_wall": "检测悬垂墙", "extruder_bed_exclude_volumes": "工具头碰撞体积",
    "default_bed_type": "默认热床类型", "grab_length": "抓取长度",
    "deretract_speed_extruder_change": "换头回抽恢复速度", "travel_speed_z": "Z 空驶速度",
    "detect_thin_wall": "检测薄壁", "infill_wall_overlap": "填充/墙重叠",
    "bridge_angle": "外部桥接方向",
    "detect_narrow_internal_solid_infill": "检测狭窄内部实心填充",
    "wrapping_detection_layers": "缠料检测层数",
    "wrapping_exclude_area": "缠料检测排除区域", "head_wrap_detect_zone": "工具头缠料检测区",
    "extruder_max_nozzle_count": "最大喷嘴数", "support_fast_purge_mode": "支撑快速冲刷模式",
    "initial_layer_speed": "首层速度", "initial_layer_infill_speed": "首层填充速度",
    "initial_layer_travel_speed": "首层空驶速度", "enable_overhang_speed": "悬垂降速",
    "initial_layer_acceleration": "首层加速度", "initial_layer_jerk": "首层 Jerk",
    "raft_first_layer_density": "底座首层密度", "raft_first_layer_expansion": "底座首层外扩",
    "support_remove_small_overhang": "忽略小悬垂", "enforce_support_layers": "强制支撑顶层",
    "support_expansion": "普通支撑外扩", "support_interface_loop_pattern": "界面闭环图案",
    "support_object_xy_distance": "支撑/模型 XY 间距",
    "outer_wall_filament_id": "外墙耗材", "inner_wall_filament_id": "内墙耗材",
    "fuzzy_skin": "毛绒表面", "support_parallel_printheads": "多打印头并行支撑",
    "cool_plate_temp_initial_layer": "低温板首层温度",
    "eng_plate_temp_initial_layer": "工程板首层温度",
    "hot_plate_temp_initial_layer": "高温板首层温度",
    "textured_plate_temp_initial_layer": "纹理板首层温度",
    "support_object_skip_flush": "支撑跳过冲刷",
    "nozzle_temperature_initial_layer": "首层喷嘴温度",
    "support_cooling_filter": "支撑冷却过滤",
    "machine_max_junction_deviation": "最大拐角偏差",
    "machine_max_acceleration_extruding": "挤出最大加速度",
    "machine_max_acceleration_retracting": "回抽最大加速度",
    "machine_max_acceleration_travel": "空驶最大加速度",
    "retract_after_wipe": "擦拭后回抽", "enable_long_retraction_when_cut": "断料时长效回抽",
    "hotend_cooling_rate": "热端降温速率",
    "machine_max_acceleration_e": "E 轴最大加速度",
    "machine_max_acceleration_x": "X 轴最大加速度",
    "machine_max_acceleration_y": "Y 轴最大加速度",
    "machine_max_acceleration_z": "Z 轴最大加速度",
    "machine_max_jerk_e": "E 轴最大 Jerk", "machine_max_jerk_x": "X 轴最大 Jerk",
    "machine_max_jerk_y": "Y 轴最大 Jerk", "machine_max_jerk_z": "Z 轴最大 Jerk",
    "machine_max_speed_e": "E 轴最大速度", "machine_max_speed_x": "X 轴最大速度",
    "machine_max_speed_y": "Y 轴最大速度", "machine_max_speed_z": "Z 轴最大速度",
    "machine_min_extruding_rate": "最小挤出流量", "machine_min_travel_rate": "最小空驶流量",
    "machine_max_force_Y": "Y 轴最大推力", "machine_bed_mass_Y": "热床质量 Y",
    "machine_max_printed_mass": "最大打印质量",
    "retract_on_top_layer": "顶层回抽", "wall_infill_order": "墙/填充顺序",
    "wipe_tower_extruder": "擦料塔耗材",
    "filament_deretraction_speed": "回抽恢复速度",
    "filament_long_retractions_when_cut": "断料长效回抽",
    "filament_retract_before_wipe": "擦拭前回抽",
    "filament_retract_lift_above": "Z 抬升下限", "filament_retract_lift_below": "Z 抬升上限",
    "filament_retract_lift_enforce": "强制 Z 抬升",
    "filament_retract_restart_extra": "回抽后额外补料",
    "filament_retract_when_changing_layer": "换层回抽",
    "filament_retraction_distances_when_cut": "断料回抽距离",
    "filament_retraction_length": "回抽长度",
    "filament_retraction_minimum_travel": "最小回抽空驶距离",
    "filament_retraction_speed": "回抽速度",
    "filament_z_hop": "Z 抬升高度", "filament_z_hop_types": "Z 抬升类型",
    "filament_wipe": "耗材擦拭", "filament_wipe_distance": "耗材擦拭距离",
    "parallel_printheads_count": "并行打印头数量",
    "bed_exclude_volume_mode": "碰撞体积模式",
    "gcode_skip_config_block": "跳过 G-code 配置块",
    "pellet_modded_printer": "颗粒料改装机", "use_3mf": "使用 3MF 而非 G-code",
    "enable_power_loss_recovery": "断电续打", "belt_printer": "皮带机模式",
    "belt_printer_infinite_y": "Y 轴无限",
    "belt_slice_rotation_angle": "皮带切片倾角",
    "belt_slice_rotation": "皮带切片倾斜轴",
    "belt_support_floor_offset": "支撑底面 Z 偏移",
    "gcode_remap_x": "G-code X 重映射", "gcode_remap_y": "G-code Y 重映射",
    "gcode_remap_z": "G-code Z 重映射",
    "belt_frame_tilt_decouple": "解除机架倾斜耦合",
    "belt_frame_tilt_angle": "机架倾斜角",
    "build_plate_tilt_x": "热床倾斜 X", "build_plate_tilt_y": "热床倾斜 Y",
    "part_cooling_fan_min_pwm": "风扇最低占空比",
    "extruder_clearance_dist_to_rod": "到光杆距离", "fan_direction": "风扇方向",
    "support_chamber_temp_control": "支撑腔温控制",
    "cooling_filter_enabled": "启用冷却过滤", "resonance_avoidance": "共振规避",
    "input_shaping_emit": "输出输入整形", "input_shaping_type": "输入整形类型",
    "bed_temperature_formula": "床温计算方式", "wipe_tower_type": "擦料塔类型",
    "tool_change_on_wipe_tower": "擦料塔换头",
    "wait_for_temp_on_wipe_tower": "擦料塔等温",
    "enable_belt_purge_tower": "启用皮带冲刷塔",
    "imex_gantry_count": "龙门数量", "imex_tools_per_gantry": "每龙门工具数",
    "imex_tool_layout": "工具 1 位置",
    "imex_nozzle_clearance_x": "喷嘴间隙 X", "imex_nozzle_clearance_y": "喷嘴间隙 Y",
    "imex_carriage_margin": "安全边距",
    "z_hop": "Z 抬升高度", "z_hop_types": "Z 抬升类型",
    "retraction_speed": "回抽速度", "deretraction_speed": "回抽恢复速度",
    "retract_when_changing_layer": "换层回抽", "wipe_distance": "擦拭距离",
    "retract_lift_above": "Z 抬升下限", "retract_lift_below": "Z 抬升上限",
    "extruder_printable_height": "挤出机可打印高度",
    "retract_length_toolchange": "换头回抽长度",
    "retract_restart_extra_toolchange": "换头额外补料",
    "long_retractions_when_cut": "断料长效回抽",
    "printer_technology": "打印机技术",
    "extruder_printable_area": "挤出机可打印区域",
    "parallel_printheads_bed_exclude_areas": "多打印头排除区域",
    "bed_exclude_area": "热床排除区域", "bed_exclude_volumes": "工具头碰撞体积",
    "extruder_type": "挤出机类型",
    "default_nozzle_volume_type": "默认喷嘴流量类型",
    "enable_overhang_bridge_fan": "悬垂/桥接强制冷却",
    "overhang_fan_threshold": "悬垂冷却触发阈值",
    "overhang_fan_speed": "悬垂/桥接风扇转速",
    "bed_type": "热床类型",
    "machine_hotend_change_time": "换热端耗时",
    "machine_prepare_compensation_time": "补偿准备耗时",
    "enable_pre_heating": "预加热",
    "hotend_heating_rate": "热端升温速率",
    "group_algo_with_time": "加热时间参与排序",
    "overhang_1_4_speed": "悬垂 0–25% 速度", "overhang_2_4_speed": "悬垂 25–50% 速度",
    "overhang_3_4_speed": "悬垂 50–75% 速度", "overhang_4_4_speed": "悬垂 75–100% 速度",
    "nozzle_flush_dataset": "喷嘴冲刷数据集",
    "input_shaping_freq_x": "X 轴整形频率", "input_shaping_freq_y": "Y 轴整形频率",
    "input_shaping_damp_x": "X 轴整形阻尼", "input_shaping_damp_y": "Y 轴整形阻尼",
    "printer_extruder_id": "打印机挤出机 ID", "printer_extruder_variant": "打印机挤出机变体",
    "master_extruder_id": "主挤出机 ID", "filament_extruder_variant": "耗材挤出机变体",
}


PAGE_MANUAL = {
    "Belt printer": "皮带机", "Belt purge tower": "皮带冲刷塔", "Brim": "Brim",
    "Filament for Features": "部件耗材", "Filament for Supports": "支撑耗材",
    "First layer speed": "首层速度", "Fuzzy skin": "毛绒表面",
    "IDEX/IQEX Configuration": "IDEX/IQEX 配置",
    "Machine frame transforms": "机架变换", "Ooze prevention": "防溢料",
    "Resonance Compensation": "共振补偿", "Material": "材料",
    "Tool change parameters with multi extruder MM printers": "换料参数（多头）",
    "Tool change parameters with single extruder MM printers": "换料参数（单头）",
    "G-code 输出": "G-code 输出", "G-code output": "G-code 输出",
}

# 枚举值的中文（Orca 中文界面术语）；.mo 漏翻的常用项在这里兜住
ENUM_ZH = {
    "none": "无", "enable": "开启", "enabled": "开启", "disabled": "关闭",
    "sparse_infill": "稀疏填充", "printer_configuration": "打印机配置",
    "Arachne": "阿刺克涅（Arachne）", "classic": "经典", "arachne": "阿刺克涅",
    "ccw": "逆时针", "cw": "顺时针",
    "rectilinear": "直线", "alignedrectilinear": "对齐直线", "zigzag": "锯齿",
    "crosszag": "交叉锯齿", "lockedzag": "锁定锯齿", "line": "线条", "grid": "网格",
    "triangles": "三角形", "tri-hexagon": "三六边形", "cubic": "立方体",
    "adaptivecubic": "自适应立方体", "quartercubic": "四分之一立方体",
    "supportcubic": "支撑立方体", "lightning": "闪电", "honeycomb": "蜂窝",
    "3dhoneycomb": "3D 蜂窝", "lateral-honeycomb": "横向蜂窝",
    "lateral-lattice": "横向晶格", "crosshatch": "交叉网格", "tpmsd": "TPMS-D",
    "tpmsfk": "TPMS-FK", "gyroid": "陀螺仪", "concentric": "同心",
    "hilbertcurve": "希尔伯特曲线", "archimedeanchords": "阿基米德弦",
    "octagramspiral": "八角螺旋", "monotonic": "单向", "monotonicline": "单向线",
    "contourconcentric": "轮廓同心", "spiralinset": "螺旋内缩",
    "Contour Concentric": "轮廓同心", "Spiral Inset": "螺旋内缩",
    "Outward": "向外", "Inward": "向内",
    "All top surfaces": "所有顶面", "Topmost surface only": "仅最顶面",
    "All solid layers": "所有实心层", "no ironing": "不熨烫",
    "Normal (auto)": "普通（自动）", "Tree (auto)": "树状（自动）",
    "Normal (manual)": "普通（手动）", "Tree (manual)": "树状（手动）",
    "Default (Grid/Organic)": "默认（网格/有机）",
    "by layer": "按层", "by object": "按对象", "as_obj_list": "按对象列表",
    "best_of": "全部最优", "snake": "蛇形", "Snake": "蛇形",
    "Best of all (shortest path)": "全部最优（最短路径）",
    "Painted only": "仅涂色区域", "Hole": "孔洞",
    "ensure_critical_only": "仅关键区域", "ensure_moderate": "中等", "ensure_all": "全部",
    "FFF": "FFF（熔融）", "SLA": "SLA（光固化）",
    "CoreXY": "十字轴（CoreXY）", "Hbot": "Hbot", "Both": "两者",
    "marlin": "Marlin", "marlin2": "Marlin2", "klipper": "Klipper",
    "reprapfirmware": "RepRapFirmware", "repetier": "Repetier", "reprap": "RepRap",
    "teacup": "Teacup", "makerware": "MakerWare", "sailfish": "Sailfish",
    "mach3": "Mach3", "machinekit": "Machinekit", "smoothie": "Smoothieware",
    "no-extrusion": "无挤出", "By First filament": "按首个耗材",
    "By Highest Temp": "按最高温度", "Front-left": "左前", "Front-right": "右前",
    "Rear-left": "左后", "Rear-right": "右后", "Aligned back": "后方对齐",
    "aligned_back": "后方对齐",
    "top": "所有顶面", "topmost": "仅最顶面", "solid": "所有实心层",
    "normal(auto)": "普通（自动）", "tree(auto)": "树状（自动）",
    "normal(manual)": "普通（手动）", "tree(manual)": "树状（手动）",
    "no_brim": "无", "outer_only": "仅外侧", "inner_only": "仅内侧",
    "outer_and_inner": "内外侧", "auto_brim": "自动",
}

# 这些键在 Orca 里属于耗材页（热床/喷嘴温度），归到耗材标签下更好找
EXTRA_TAB = {
    "cool_plate_temp": ("filament", "热床温度"), "eng_plate_temp": ("filament", "热床温度"),
    "hot_plate_temp": ("filament", "热床温度"), "textured_plate_temp": ("filament", "热床温度"),
    "cool_plate_temp_initial_layer": ("filament", "热床温度"),
    "eng_plate_temp_initial_layer": ("filament", "热床温度"),
    "hot_plate_temp_initial_layer": ("filament", "热床温度"),
    "textured_plate_temp_initial_layer": ("filament", "热床温度"),
    "supertack_plate_temp": ("filament", "热床温度"),
    "supertack_plate_temp_initial_layer": ("filament", "热床温度"),
}

TAB_IDS = {
    "Quality": ("quality", "质量"),
    "Strength": ("strength", "强度"),
    "Speed": ("speed", "速度"),
    "Support": ("support", "支撑"),
    "Multimaterial": ("multi", "多材料"),
    "Others": ("others", "其他"),
    "Printer": ("printer", "机器"),
    "Filament": ("filament", "耗材"),
}


def read(path):
    with open(path, encoding="utf-8", errors="replace") as f:
        return f.read()


def parse_mo(path):
    b = open(path, "rb").read()
    assert int.from_bytes(b[0:4], "little") == 0x950412DE
    n = int.from_bytes(b[8:12], "little")
    oo = int.from_bytes(b[12:16], "little")
    to = int.from_bytes(b[16:20], "little")
    out = {}
    for i in range(n):
        ln = int.from_bytes(b[oo + i * 8:oo + i * 8 + 4], "little")
        lo = int.from_bytes(b[oo + i * 8 + 4:oo + i * 8 + 8], "little")
        tn = int.from_bytes(b[to + i * 8:to + i * 8 + 4], "little")
        tо = int.from_bytes(b[to + i * 8 + 4:to + i * 8 + 8], "little")
        s = b[lo:lo + ln].decode("utf-8", "replace")
        t = b[tо:tо + tn].decode("utf-8", "replace")
        if t:
            out[s] = t
    return out


MO_D = parse_mo(MO)


def zh(s):
    return MO_D.get(s, s)


KEY_RE = re.compile(r'this->add\("([^"]+)",\s*(co\w+)\)')
LABEL_RE = re.compile(r'def->label\s*=\s*L\("((?:[^"\\]|\\.)*)"\)')
CAT_RE = re.compile(r'def->category\s*=\s*L\("((?:[^"\\]|\\.)*)"\)')
ENUM_VAL_RE = re.compile(r'def->enum_values\.push_back\("([^"]+)"\)')
ENUM_LAB_RE = re.compile(r'def->enum_labels\.push_back\(L\("((?:[^"\\]|\\.)*)"\)\)')

TYPE_MAP = {
    "coFloat": "float", "coInt": "int", "coBool": "bool", "coPercent": "percent",
    "coString": "str", "coEnum": "enum", "coFloats": "list", "coInts": "list",
    "coPoints": "list", "coStrings": "list", "coPoint": "str", "coFloatOrPercent": "str",
    "coFloatsOrPercents": "list", "coPoint3": "str", "coInts2": "list",
}


def parse_cpp(paths):
    info = {}
    order = 0
    for path in paths:
        if not os.path.exists(path):
            continue
        src = read(path)
        for m in KEY_RE.finditer(src):
            key, ctype = m.group(1), m.group(2)
            if key in info:
                continue
            seg = src[m.end():m.end() + 2500]
            nxt = src.find("this->add(", m.end())
            eseg = src[m.end():nxt if nxt > 0 else m.end() + 2500]
            lab = LABEL_RE.search(seg)
            cat = CAT_RE.search(seg)
            vals = ENUM_VAL_RE.findall(eseg)
            labs = ENUM_LAB_RE.findall(eseg)
            info[key] = {
                "type": TYPE_MAP.get(ctype, "str"),
                "label": lab.group(1).replace('\\"', '"') if lab else "",
                "category": cat.group(1) if cat else "",
                "enum_values": vals,
                "enum_labels": labs,
                "idx": order,
            }
            order += 1
    return info


METHOD_RE = re.compile(r'void (Tab\w+)::build\(\)\s*\{')
PAGE_RE = re.compile(r'add_options_page\(L\("((?:[^"\\]|\\.)*)"\)')
GROUP_RE = re.compile(r'new_optgroup\(L\("((?:[^"\\]|\\.)*)"\)')
LINE_RE = re.compile(r'append_single_option_line\("([^"]+)"')


def parse_tabs(paths):
    seq = {}
    for path in paths:
        if not os.path.exists(path):
            continue
        src = read(path)
        marks = [(m.start(), m.group(1)) for m in METHOD_RE.finditer(src)]
        marks.append((len(src), "EOF"))
        for i in range(len(marks) - 1):
            start, cls = marks[i]
            end = marks[i + 1][0]
            if cls not in ("TabPrint", "TabFilament", "TabPrinter"):
                continue
            body = src[start:end]
            page = ""
            page_no = -1
            group = ""
            group_no = -1
            line_no = 0
            for ln in body.splitlines():
                mp = PAGE_RE.search(ln)
                if mp:
                    page = mp.group(1)
                    page_no += 1
                    group_no = -1
                    line_no = 0
                    continue
                mg = GROUP_RE.search(ln)
                if mg:
                    group = mg.group(1)
                    group_no += 1
                    line_no = 0
                    continue
                ml = LINE_RE.search(ln)
                if ml:
                    key = ml.group(1)
                    if key not in seq:
                        seq[key] = {
                            "cls": cls, "page": page, "group": group,
                            "page_no": page_no, "group_no": group_no, "line_no": line_no,
                        }
                    line_no += 1
    return seq


CPP_INFO = parse_cpp(CPP)
TAB_INFO = parse_tabs(TAB)

old = json.load(open(os.path.join(ASSETS, "params.json"), encoding="utf-8"))
items = [x for x in old["items"] if x["k"] not in DROP]

cls_tab = {"TabPrint": None, "TabFilament": "Filament", "TabPrinter": "Printer"}
# TabPrint 的页名本身决定 tab
print_page_tab = {
    "Quality": "Quality", "Strength": "Strength", "Speed": "Speed",
    "Support": "Support", "Multimaterial": "Multimaterial", "Others": "Others",
}

out = []
stat = {"tab": 0, "cat": 0, "none": 0, "label_cn": 0}
for it in items:
    k = it["k"]
    t = TAB_INFO.get(k)
    c = CPP_INFO.get(k)
    tab_en = ""
    page = group = ""
    page_no = group_no = line_no = 999
    if t:
        tab_en = cls_tab.get(t["cls"]) or print_page_tab.get(t["page"], "")
        page, group = t["page"], t["group"]
        page_no, group_no, line_no = t["page_no"], t["group_no"], t["line_no"]
        if tab_en:
            stat["tab"] += 1
    if not tab_en and c and c["category"] in TAB_IDS:
        tab_en = c["category"]
        stat["cat"] += 1
    if not tab_en:
        # 老 params.json 的分组能大致区分机器/耗材/工艺
        fallback = {"machine": "Printer", "filament": "Filament"}.get(it.get("g"), "Others")
        tab_en = fallback
        stat["none"] += 1

    tab_id, tab_cn = TAB_IDS[tab_en]
    label_en = c["label"] if c else ""
    label_cn = zh(label_en) if label_en else ""
    if label_cn:
        stat["label_cn"] += 1
    it["g"] = tab_id
    it["pg"] = PAGE_MANUAL.get(page) or (zh(page) if page else "")
    it["gr"] = PAGE_MANUAL.get(group) or (zh(group) if group else "")
    it["l"] = MANUAL.get(k) or label_cn or ""
    it["le"] = label_en
    if k in EXTRA_TAB:
        tid, pg2 = EXTRA_TAB[k]
        it["g"] = tid
        it["pg"] = pg2
    if c and c.get("enum_values"):
        vals = c["enum_values"]
        if not vals:
            vals = []
        labs = c["enum_labels"] if len(c["enum_labels"]) == len(vals) else []
        if vals:
            it["o"] = vals
            base = labs if labs else vals
            it["ol"] = [ENUM_ZH.get(v) or zh(base[i]) for i, v in enumerate(vals)]
        if it.get("t") != "enum" and c["type"] == "enum":
            it["t"] = "enum"
    it["_sort"] = (list(TAB_IDS).index(tab_en), max(page_no, 0), max(group_no, 0),
                   max(line_no, 0), c["idx"] if c else 9999)
    out.append(it)

out.sort(key=lambda x: x["_sort"])
for it in out:
    it.pop("_sort", None)
    if not it.get("le"):
        it.pop("le", None)

groups = [{"id": i, "name": n} for i, n in [
    ("quality", "质量"), ("strength", "强度"), ("speed", "速度"), ("support", "支撑"),
    ("multi", "多材料"), ("others", "其他"), ("printer", "机器"), ("filament", "耗材"),
]]

data = {"groups": groups, "items": out}
path = os.path.join(ASSETS, "params.json")
with open(path, "w", encoding="utf-8") as f:
    json.dump(data, f, ensure_ascii=False, separators=(",", ":"))

print("items", len(out), "stats", stat)
uniq_cn = len({i["l"] for i in out if i["l"]})
print("有中文名", sum(1 for i in out if i["l"]), "/", len(out), "不重复", uniq_cn)
print("无中文前 20:", [i["k"] for i in out if not i["l"]][:20])
print("分组统计:", {g["id"]: sum(1 for i in out if i["g"] == g["id"]) for g in groups})
