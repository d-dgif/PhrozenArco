package com.arco.slicer

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.File
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.min

// 配色常量见 Theme.kt（Bg / Panel / Accent …），随主题切换动态变化

private val LightColors = lightColorScheme(
    primary = Accent,
    onPrimary = Color.White,
    background = Bg,
    onBackground = TextMain,
    surface = Panel,
    onSurface = TextMain,
    surfaceVariant = Panel2,
    onSurfaceVariant = Muted
)

private val DarkColors = darkColorScheme(
    primary = Accent,
    onPrimary = Color(0xFF1A0F08),
    background = Bg,
    onBackground = TextMain,
    surface = Panel,
    onSurface = TextMain,
    surfaceVariant = Panel2,
    onSurfaceVariant = Muted
)

data class Preset(val id: String, val name: String, val zh: String, val layerHeight: Float)

fun loadPresets(context: Context): List<Preset> = try {
    val json = context.assets.open("presets.json").bufferedReader().use { it.readText() }
    val arr = JSONArray(json)
    (0 until arr.length()).map { i ->
        val o = arr.getJSONObject(i)
        Preset(o.optString("id"), o.optString("name"), o.optString("zh"),
            o.optDouble("layer_height", 0.2).toFloat())
    }
} catch (e: Exception) {
    emptyList()
}

/** 软件渲染分辨率：兜底模式别再拖垮手机 */
private fun renderDims(size: IntSize, faces: Int): Pair<Int, Int> {
    val cap = if (faces > 150_000) 420 else 640
    val w = min(size.width, cap).coerceAtLeast(8)
    val h = (w * size.height / maxOf(size.width, 1)).coerceAtLeast(8)
    return w to h
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Themes.load(this)
        setContent {
            val bgIsLight = ((Themes.current.bg shr 16) and 0xFF) > 0xA0
            MaterialTheme(colorScheme = if (bgIsLight) LightColors else DarkColors) {
                Surface(color = Bg, modifier = Modifier.fillMaxSize()) { ArcoApp() }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ArcoApp() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val presets = remember { loadPresets(context) }
    val prefs = remember { context.getSharedPreferences("arco", Context.MODE_PRIVATE) }
    val params = remember { Params.all(context) }
    val filaments = remember { Filaments.load(context) }
    val listKeys = remember { Params.listKeys(context) }

    var objects by remember { mutableStateOf<List<PlateObject>>(emptyList()) }
    var selectedId by remember { mutableIntStateOf(-1) }
    var fileName by remember { mutableStateOf("") }
    var presetIndex by remember {
        mutableIntStateOf(presets.indexOfFirst { it.zh.startsWith("0.20") && it.id.contains("Fast") }.coerceAtLeast(0))
    }
    var overrides by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var infill by remember { mutableIntStateOf(15) }
    var support by remember { mutableStateOf(false) }
    var tree by remember { mutableStateOf(true) }
    var brim by remember { mutableStateOf(false) }
    var panelOpen by remember { mutableStateOf(false) }
    var showParams by remember { mutableStateOf(false) }
    var useGpu by remember { mutableStateOf(prefs.getBoolean("gpu", true)) }
    var filamentIndex by remember {
        mutableIntStateOf(
            filaments.indexOfFirst { it.id == prefs.getString("filament", "arco_pla") }.coerceAtLeast(0)
        )
    }
    var showFilaments by remember { mutableStateOf(false) }

    var slicing by remember { mutableStateOf(false) }
    var stage by remember { mutableStateOf("") }
    var elapsed by remember { mutableIntStateOf(0) }
    var gcode by remember { mutableStateOf<GcodeModel?>(null) }
    var gcodeFile by remember { mutableStateOf<File?>(null) }
    var summary by remember { mutableStateOf<GcodeParser.Summary?>(null) }
    var layerIndex by remember { mutableIntStateOf(0) }
    var solidPreview by remember { mutableStateOf(true) }
    var showPreview by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var showSettings by remember { mutableStateOf(false) }
    // 1.3.6 修：外网 / 内网两个框以前会把当前生效地址当外网填，导致内外网显示反了。
    // 老版本存进 printer / printerLan 的值也按同一条错误规则落盘，这里一次性换回来。
    remember {
        val a = prefs.getString("printer", "") ?: ""
        val b = prefs.getString("printerLan", "") ?: ""
        if (!prefs.getBoolean("lanSwap136", false)) {
            if (a.isNotBlank() && b.isNotBlank() && isPrivate(a) && !isPrivate(b)) {
                prefs.edit().putString("printer", b).putString("printerLan", a)
                    .putBoolean("lanSwap136", true).apply()
            } else {
                prefs.edit().putBoolean("lanSwap136", true).apply()
            }
        }
        true
    }
    val urlPair = remember { ArcoPrefs.urls(context) }
    var printerUrl by remember {
        mutableStateOf(
            (prefs.getString("printer", "") ?: "").ifBlank { urlPair.first }
        )
    }
    var printerAlt by remember {
        mutableStateOf(
            (prefs.getString("printerLan", "") ?: "").ifBlank { urlPair.second }
        )
    }
    val lanFirst = remember { ArcoPrefs.preferLan(context) }
    var toast by remember { mutableStateOf<String?>(null) }

    val cam = remember { Camera() }
    val scene = remember { GlScene() }
    remember { scene.camera = cam; true }
    var camTick by remember { mutableIntStateOf(0) }
    var size by remember { mutableStateOf(IntSize(1, 1)) }

    val totalFaces = objects.sumOf { it.part.count }
    val stride = if (totalFaces > 120_000) 2 else 1
    val presetId = presets.getOrNull(presetIndex)?.id ?: ""

    LaunchedEffect(presetId) {
        if (presetId.isNotEmpty()) overrides = Params.loadOverrides(prefs, presetId)
    }
    LaunchedEffect(objects) {
        scene.objects = objects
        scene.geometryVersion++
    }
    LaunchedEffect(selectedId) { scene.selectedId = selectedId }
    LaunchedEffect(gcode) {
        scene.gcode = gcode
        scene.gcodeVersion++
    }
    LaunchedEffect(layerIndex) { scene.layerIndex = layerIndex }
    LaunchedEffect(solidPreview, objects) {
        scene.solidPreview = solidPreview
        scene.solidVersion++
    }
    LaunchedEffect(showPreview) { scene.preview = showPreview }
    SideEffect {
        scene.onPick = { id -> if (id >= 0) selectedId = id }
        scene.onDrag = { id, dx, dy ->
            objects = objects.map {
                if (it.id == id) it.copy(
                    x = (it.x + dx).coerceIn(0f, 300f),
                    y = (it.y + dy).coerceIn(0f, 300f)
                ) else it
            }
        }
    }

    LaunchedEffect(slicing) {
        if (slicing) {
            elapsed = 0
            while (true) {
                delay(1000)
                elapsed += 1
            }
        }
    }

    val applyParts: (List<Part>) -> Unit = { parts ->
        scope.launch {
            val initial = parts.mapIndexed { i, p -> PlateObject(id = i, part = p) }
            stage = "自动摆盘"
            objects = withContext(Dispatchers.Default) { Plate.arrange(initial) }
            selectedId = objects.firstOrNull()?.id ?: -1
            showPreview = false
            gcode = null
            cam.zoom = 1f
            cam.panX = 0f
            cam.panY = 0f
            camTick++
            toast = "${parts.size} 个对象 · ${parts.sumOf { it.count }} 面"
            stage = ""
            slicing = false
        }
    }

    var plateChoices by remember { mutableStateOf<List<Part>?>(null) }

    val loadModel: (Uri) -> Unit = { uri ->
        scope.launch {
            slicing = true
            stage = "读取模型"
            val res = withContext(Dispatchers.IO) { runCatching { Meshes.loadParts(context, uri) } }
            res.onSuccess { parts ->
                fileName = Meshes.displayName(context, uri).ifBlank { "模型" }
                val plates = parts.map { it.plate }.distinct().sorted()
                if (plates.size > 1) {
                    // 多盘工程文件：先问要第几盘
                    plateChoices = parts
                    stage = ""
                    slicing = false
                } else {
                    applyParts(parts)
                }
            }.onFailure {
                errorMsg = "这个模型读不出来：${it.message}"
                stage = ""
                slicing = false
            }
        }
    }

    LaunchedEffect(Unit) {
        val uri = (context as? android.app.Activity)?.intent?.data
        if (uri != null) loadModel(uri)
    }

    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) loadModel(uri)
    }

    val bitmap by produceState<android.graphics.Bitmap?>(
        null, objects, cam.yaw, cam.pitch, cam.zoom, cam.panX, cam.panY, camTick,
        size, showPreview, layerIndex, selectedId, useGpu, solidPreview
    ) {
        if (useGpu) return@produceState
        if (size.width < 8 || size.height < 8) return@produceState
        delay(20)
        val (w, h) = renderDims(size, totalFaces)
        val gc = gcode
        val bmp = withContext(Dispatchers.Default) {
            if (showPreview && !solidPreview && gc != null && gc.layers.isNotEmpty()) {
                Renderer.renderGcode(w, h, cam, gc.layers, layerIndex)
            } else {
                Renderer.renderModel(w, h, cam, objects, selectedId, stride)
            }
        }
        if (coroutineContext[Job]?.isActive == true) value = bmp
    }

    Column(Modifier.fillMaxSize()) {
        // ---------- 顶栏 ----------
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(start = 16.dp, end = 8.dp, top = 10.dp, bottom = 6.dp)
        ) {
            Box(Modifier.size(9.dp).background(Accent, RoundedCornerShape(50)))
            Spacer(Modifier.width(8.dp))
            Text("Arco 切片", fontSize = 18.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.width(8.dp))
            Box(Modifier.background(Panel, RoundedCornerShape(50)).padding(horizontal = 8.dp, vertical = 3.dp)) {
                Text("0.4 · 300³", fontSize = 11.sp, color = Muted)
            }
            Spacer(Modifier.weight(1f))
            if (showPreview) {
                TextButton(onClick = { showPreview = false }) { Text("返回摆盘", fontSize = 12.sp, color = Muted) }
            }
            IconButton(onClick = { showSettings = true }) {
                Icon(Icons.Filled.Settings, contentDescription = "设置", tint = TextMain)
            }
        }

        // ---------- 3D 画布 ----------
        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 12.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(CanvasBg)
                .onSizeChanged { size = it }
        ) {
            if (useGpu) {
                GlCanvas(
                    scene = scene,
                    renderKey = listOf(objects, selectedId, gcode, layerIndex, showPreview, solidPreview, camTick, Themes.current.id),
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                SoftwareCanvas(
                    bitmap = bitmap,
                    objects = objects,
                    cam = cam,
                    showPreview = showPreview,
                    size = size,
                    totalFaces = totalFaces,
                    onPick = { selectedId = it },
                    onDrag = { id, dx, dy ->
                        objects = objects.map {
                            if (it.id == id) it.copy(
                                x = (it.x + dx).coerceIn(0f, 300f),
                                y = (it.y + dy).coerceIn(0f, 300f)
                            ) else it
                        }
                    },
                    onCamChange = { camTick++ }
                )
            }

            Column(Modifier.align(Alignment.TopStart).padding(10.dp)) {
                val chipMod = Modifier
                    .background(ChipBg, RoundedCornerShape(8.dp))
                    .padding(horizontal = 8.dp, vertical = 4.dp)
                if (fileName.isNotEmpty()) {
                    Box(chipMod) { Text(fileName, fontSize = 10.sp, color = Muted, maxLines = 1) }
                }
                if (objects.isNotEmpty()) {
                    Spacer(Modifier.height(4.dp))
                    Box(chipMod) {
                        Text(
                            "${objects.size} 个对象 · $totalFaces 面 · ${if (useGpu) "GPU" else "CPU"}",
                            fontSize = 10.sp, color = ChipText
                        )
                    }
                }
            }

            Column(Modifier.align(Alignment.TopEnd).padding(8.dp), horizontalAlignment = Alignment.End) {
                SmallAction(if (cam.pitch > 60f) "斜视" else "俯视") {
                    cam.pitch = if (cam.pitch > 60f) 22f else 84f
                    camTick++
                }
                Spacer(Modifier.height(6.dp))
                SmallAction("复位视角") {
                    cam.yaw = 38f; cam.pitch = 52f; cam.zoom = 1f; cam.panX = 0f; cam.panY = 0f
                    camTick++
                }
            }

            if (slicing) {
                Column(
                    Modifier.align(Alignment.Center)
                        .background(OverlayBg, RoundedCornerShape(14.dp))
                        .padding(horizontal = 18.dp, vertical = 14.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    CircularProgressIndicator(color = Accent, strokeWidth = 2.dp, modifier = Modifier.size(30.dp))
                    Spacer(Modifier.height(10.dp))
                    Text(stage.ifEmpty { "运算中" }, fontSize = 12.sp, color = TextMain)
                    Text("${elapsed}s · 全程本机计算", fontSize = 10.sp, color = ChipText)
                }
            }

            if (objects.isEmpty() && !slicing) {
                Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("导入 STL / 3MF / OBJ 开始", fontSize = 13.sp, color = Muted)
                    Spacer(Modifier.height(6.dp))
                    Button(
                        onClick = { pickFile.launch(arrayOf("*/*")) },
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Color(0xFF1A0F08))
                    ) { Text("选文件") }
                    Spacer(Modifier.height(6.dp))
                    Text("手指按住模型直接拖 = 摆盘", fontSize = 10.sp, color = Color(0xFF66707C))
                }
            }

            if (showPreview) {
                Row(
                    Modifier.align(Alignment.BottomStart).padding(10.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    PreviewTab("实体", solidPreview) { solidPreview = true }
                    PreviewTab("走线", !solidPreview) { solidPreview = false }
                }
                val gc = gcode
                if (gc != null && gc.layers.isNotEmpty()) {
                    val cur = gc.layers[layerIndex.coerceIn(0, gc.layers.size - 1)]
                    Box(Modifier.align(Alignment.BottomEnd).padding(10.dp)) {
                        Box(Modifier.background(ChipBg, RoundedCornerShape(8.dp)).padding(horizontal = 8.dp, vertical = 4.dp)) {
                            Text("Z ${"%.2f".format(cur.z)} mm · 第 ${layerIndex + 1}/${gc.layers.size} 层", fontSize = 10.sp, color = ChipText)
                        }
                    }
                }
            }
        }

        // ---------- 底部面板 ----------
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
            if (!showPreview) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CompactButton(if (objects.isEmpty()) "导入模型" else "再导入") { pickFile.launch(arrayOf("*/*")) }
                    Spacer(Modifier.width(4.dp))
                    TextButton(onClick = {
                        if (objects.isNotEmpty()) {
                            objects = Plate.arrange(objects)
                            selectedId = objects.firstOrNull()?.id ?: -1
                            toast = "已自动摆盘"
                        }
                    }) { Text("摆盘", fontSize = 12.sp, color = Accent) }
                    TextButton(onClick = { showParams = true }) {
                        Text(
                            if (overrides.isEmpty()) "工艺参数" else "工艺参数 ${overrides.size}",
                            fontSize = 12.sp, color = Accent
                        )
                    }
                    TextButton(onClick = { showFilaments = true }) {
                        Text(
                            "耗材 " + (filaments.getOrNull(filamentIndex)?.zh?.substringBefore("（") ?: "PLA"),
                            fontSize = 12.sp, color = Accent, maxLines = 1
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    IconButton(onClick = { panelOpen = !panelOpen }) {
                        Icon(
                            if (panelOpen) Icons.Filled.ExpandMore else Icons.Filled.ExpandLess,
                            contentDescription = "参数", tint = TextMain
                        )
                    }
                }

                if (objects.isNotEmpty()) {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(objects, key = { it.id }) { o ->
                            FilterChip(
                                selected = o.id == selectedId,
                                onClick = { selectedId = o.id },
                                label = {
                                    Text(
                                        "${o.name.take(8)} ${"%.0f".format(o.footprintW)}×${"%.0f".format(o.footprintH)}",
                                        fontSize = 11.sp
                                    )
                                }
                            )
                        }
                    }
                }

                if (panelOpen) {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = Panel),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp)
                    ) {
                        Column(
                            Modifier
                                .heightIn(max = 220.dp)
                                .verticalScroll(rememberScrollState())
                                .padding(12.dp)
                        ) {
                            val sel = objects.firstOrNull { it.id == selectedId }
                            if (sel != null) {
                                SliderRow("X", "${sel.x.toInt()}") {
                                    Slider(value = sel.x, onValueChange = { v ->
                                        objects = objects.map { if (it.id == sel.id) it.copy(x = v) else it }
                                    }, valueRange = 0f..300f, colors = sliderColors())
                                }
                                SliderRow("Y", "${sel.y.toInt()}") {
                                    Slider(value = sel.y, onValueChange = { v ->
                                        objects = objects.map { if (it.id == sel.id) it.copy(y = v) else it }
                                    }, valueRange = 0f..300f, colors = sliderColors())
                                }
                                SliderRow("旋转", "${sel.rotation.toInt()}°") {
                                    Slider(value = sel.rotation, onValueChange = { v ->
                                        objects = objects.map { if (it.id == sel.id) it.copy(rotation = v) else it }
                                    }, valueRange = 0f..360f, colors = sliderColors())
                                }
                                // 选哪一面朝下贴在床上（不用再靠缩小硬塞）
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text("底面", fontSize = 12.sp, color = Muted, modifier = Modifier.width(42.dp))
                                    val faces = listOf(
                                        "上" to 0, "下" to 1, "右" to 2,
                                        "左" to 3, "后" to 4, "前" to 5
                                    )
                                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        items(faces) { (label, face) ->
                                            FilterChip(
                                                selected = false,
                                                onClick = {
                                                    val id = sel.id
                                                    val faceIdx = face
                                                    scope.launch {
                                                        stage = "调整摆放"
                                                        slicing = true
                                                        val src = objects.firstOrNull { it.id == id }?.part
                                                        val np: Part? = if (src == null) null else withContext(Dispatchers.Default) {
                                                            rotateToBed(src, faceIdx)
                                                        }
                                                        slicing = false
                                                        stage = ""
                                                        if (np != null) {
                                                            val fixed: Part = np
                                                            objects = objects.map {
                                                                if (it.id == id) {
                                                                    Plate.fitSingle(it.copy(part = fixed, rotation = 0f)).copy(id = id)
                                                                } else it
                                                            }
                                                            selectedId = id
                                                            toast = "已把「$label」面朝下贴床"
                                                        }
                                                    }
                                                },
                                                label = { Text(label, fontSize = 11.sp) }
                                            )
                                        }
                                    }
                                }
                                SliderRow("缩放", "${(sel.scale * 100).toInt()}%") {
                                    Slider(value = sel.scale, onValueChange = { v ->
                                        objects = objects.map { if (it.id == sel.id) it.copy(scale = v) else it }
                                    }, valueRange = 0.1f..3f, colors = sliderColors())
                                }
                                Row {
                                    TextButton(onClick = {
                                        val id = sel.id
                                        objects = objects.filter { it.id != id }
                                        selectedId = objects.firstOrNull()?.id ?: -1
                                    }) { Text("删除", fontSize = 12.sp, color = Muted) }
                                    TextButton(onClick = {
                                        val target = sel
                                        scope.launch {
                                            slicing = true
                                            stage = "拆分网格"
                                            val pieces = withContext(Dispatchers.Default) {
                                                Meshes.splitParts(target.part)
                                            }
                                            slicing = false
                                            stage = ""
                                            if (pieces.size <= 1) {
                                                toast = "「${target.name}」是单一实体，不用拆"
                                            } else {
                                                val merged = objects.filter { it.id != target.id } +
                                                    pieces.mapIndexed { i, pc ->
                                                        PlateObject(
                                                            id = 0,
                                                            part = Part("${target.name} ${i + 1}", pc.tris)
                                                        )
                                                    }
                                                objects = Plate.arrange(merged)
                                                selectedId = objects.firstOrNull()?.id ?: -1
                                                toast = "拆成 ${pieces.size} 块，多余的可以选中后删除"
                                            }
                                        }
                                    }) { Text("拆分", fontSize = 12.sp, color = Accent) }
                                    TextButton(onClick = {
                                        objects = objects.map { if (it.id == sel.id) it.copy(rotation = 0f, scale = 1f) else it }
                                    }) { Text("复位", fontSize = 12.sp, color = Muted) }
                                    TextButton(onClick = {
                                        objects = objects.map { if (it.id == sel.id) it.copy(x = 150f, y = 150f) else it }
                                    }) { Text("挪到床心", fontSize = 12.sp, color = Muted) }
                                    TextButton(onClick = {
                                        val s2 = objects.firstOrNull { it.id == sel.id }
                                        if (s2 != null) objects = objects.map { if (it.id == s2.id) Plate.fitSingle(s2) else it }
                                    }) { Text("缩到床内", fontSize = 12.sp, color = Muted) }
                                }
                            }

                            var expanded by remember { mutableStateOf(false) }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("质量", fontSize = 12.sp, color = Muted, modifier = Modifier.width(42.dp))
                                ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = !expanded }) {
                                    OutlinedTextField(
                                        value = presets.getOrNull(presetIndex)?.zh ?: "—",
                                        onValueChange = {}, readOnly = true,
                                        trailingIcon = { Icon(Icons.Filled.ArrowDropDown, null, tint = Muted) },
                                        textStyle = androidx.compose.ui.text.TextStyle(fontSize = 13.sp, color = TextMain),
                                        colors = OutlinedTextFieldDefaults.colors(
                                            focusedContainerColor = Panel2, unfocusedContainerColor = Panel2,
                                            focusedBorderColor = Line, unfocusedBorderColor = Line
                                        ),
                                        shape = RoundedCornerShape(12.dp),
                                        modifier = Modifier.weight(1f).menuAnchor()
                                    )
                                    ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                                        presets.forEachIndexed { i, p ->
                                            DropdownMenuItem(text = { Text(p.zh, fontSize = 13.sp) },
                                                onClick = { presetIndex = i; expanded = false })
                                        }
                                    }
                                }
                            }

                            SliderRow("填充", "$infill%") {
                                Slider(value = infill.toFloat(), onValueChange = { infill = it.toInt() },
                                    valueRange = 0f..100f, steps = 19, colors = sliderColors())
                            }

                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilterChip(selected = support, onClick = {
                                    support = !support; tree = support
                                }, label = { Text("支撑", fontSize = 12.sp) })
                                FilterChip(selected = support && tree, enabled = support, onClick = { tree = !tree },
                                    label = { Text("树状", fontSize = 12.sp) })
                                FilterChip(selected = brim, onClick = { brim = !brim },
                                    label = { Text("裙边", fontSize = 12.sp) })
                            }
                        }
                    }
                }

                Spacer(Modifier.height(6.dp))

                Button(
                    onClick = {
                        val preset = presets.getOrNull(presetIndex) ?: return@Button
                        if (objects.isEmpty()) return@Button
                        val snapshot = objects
                        val ov = overrides
                        scope.launch {
                            slicing = true
                            stage = "合成盘面"
                            try {
                                val baked = withContext(Dispatchers.IO) { Plate.bake(snapshot) }
                                stage = "准备配置"
                                val cfg = ConfigStore.build(
                                    context,
                                    SliceOptions(preset.id, infill, support, tree, brim),
                                    ov,
                                    filaments.getOrNull(filamentIndex),
                                    listKeys
                                )
                                val out = File(
                                    context.getExternalFilesDir("gcode") ?: context.filesDir,
                                    "arco_${System.currentTimeMillis()}.gcode"
                                )
                                val result = withContext(Dispatchers.IO) {
                                    OrcaEngine.slice(baked, cfg, out) { m ->
                                        scope.launch(Dispatchers.Main) { stage = m }
                                    }
                                }
                                stage = "解析层数据"
                                val parsed = withContext(Dispatchers.Default) { GcodeParser.parse(out) }
                                gcode = parsed
                                gcodeFile = result.gcode
                                val eng = GcodeParser.readSummary(result.summaryJson)
                                val fil = filaments.getOrNull(filamentIndex)
                                val dens = fil?.values?.get("filament_density")?.optString(0)?.toDoubleOrNull() ?: 1.24
                                val dia = fil?.values?.get("filament_diameter")?.optString(0)?.toDoubleOrNull() ?: 1.75
                                val localG = parsed.grams(dens, dia)
                                summary = when {
                                    eng != null && (eng.seconds > 0 || eng.grams > 0) -> eng
                                    localG > 0 || parsed.timeSec > 0 ->
                                        GcodeParser.Summary(parsed.timeSec, localG, "")
                                    else -> null
                                }
                                layerIndex = (parsed.layers.size - 1).coerceAtLeast(0)
                                toast = when {
                                    parsed.truncated -> "路径太多（已超 ${parsed.segments / 1000}k 段），后半段没有载入"
                                    parsed.infillSparsity > 1 -> "满盘路径多，内部稀疏填充按 1/${parsed.infillSparsity} 抽稀显示，外形完整"
                                    else -> toast
                                }
                                showPreview = true
                                panelOpen = false
                                baked.delete()
                            } catch (t: Throwable) {
                                errorMsg = t.message ?: t.javaClass.simpleName
                            } finally {
                                slicing = false
                                stage = ""
                            }
                        }
                    },
                    enabled = objects.isNotEmpty() && !slicing,
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Accent, contentColor = Color(0xFF1A0F08),
                        disabledContainerColor = Color(0xFF2A313B), disabledContentColor = Color(0xFF5D6875)
                    ),
                    modifier = Modifier.fillMaxWidth().height(48.dp)
                ) {
                    Text(if (slicing) "切片中… ${elapsed}s" else "切 片", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                }
            } else {
                val gc = gcode
                Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(14.dp)) {
                    Column(Modifier.padding(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            StatCell("时长", summary?.timeText ?: "--", Modifier.weight(1f))
                            StatCell("耗材", summary?.let { if (it.grams > 0) "%.2f g".format(it.grams) else "--" } ?: "--", Modifier.weight(1f))
                            StatCell("层数", "${gc?.layers?.size ?: 0}", Modifier.weight(1f))
                            StatCell("路径", gc?.let { "${it.segments / 1000}k" } ?: "--", Modifier.weight(1f))
                        }
                        if (gc != null && gc.layers.isNotEmpty()) {
                            Slider(
                                value = layerIndex.toFloat(), onValueChange = { layerIndex = it.toInt() },
                                valueRange = 0f..(gc.layers.size - 1).toFloat(),
                                colors = sliderColors()
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                FeatureColors.entries.forEach { (name, _, color) ->
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Box(Modifier.size(7.dp).background(Color(color), RoundedCornerShape(50)))
                                        Spacer(Modifier.width(4.dp))
                                        Text(name, fontSize = 10.sp, color = Muted)
                                    }
                                }
                            }
                        }
                    }
                }

                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { gcodeFile?.let { shareFile(context, it) } },
                        modifier = Modifier.weight(1f), shape = RoundedCornerShape(12.dp)
                    ) { Text("分享 G-code", fontSize = 13.sp) }

                    Button(
                        onClick = {
                            val f = gcodeFile ?: return@Button
                            if (printerUrl.isBlank() && printerAlt.isBlank()) {
                                showSettings = true
                                toast = "先在 ARCO3D 首页添加打印机，或在这里填地址"
                                return@Button
                            }
                            scope.launch {
                                toast = "上传中…"
                                toast = withContext(Dispatchers.IO) {
                                    // 内网优先：先打内网，失败回落外网；否则反过来
                                    if (lanFirst && printerAlt.isNotBlank()) {
                                        Moonraker.sendWithFallback(printerAlt, printerUrl, f)
                                    } else {
                                        Moonraker.sendWithFallback(printerUrl, printerAlt, f)
                                    }
                                }
                            }
                        },
                        modifier = Modifier.weight(1f), shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Color(0xFF1A0F08))
                    ) { Text("推送打印", fontSize = 13.sp) }
                }
                if (toast != null) {
                    Spacer(Modifier.height(4.dp))
                    Text(toast!!, fontSize = 11.sp, color = Muted)
                }
            }
        }
    }

    if (showFilaments) {
        AlertDialog(
            onDismissRequest = { showFilaments = false },
            title = { Text("选择耗材", fontSize = 16.sp) },
            text = {
                Column(
                    Modifier
                        .heightIn(max = 420.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    filaments.forEachIndexed { i, f ->
                        val temp = f.values["nozzle_temperature"]?.optString(0) ?: ""
                        val bed = f.values["hot_plate_temp"]?.optString(0) ?: ""
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .pointerInput(f.id) {
                                    detectTapGestures {
                                        filamentIndex = i
                                        prefs.edit().putString("filament", f.id).apply()
                                        showFilaments = false
                                    }
                                }
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(selected = i == filamentIndex, onClick = {
                                filamentIndex = i
                                prefs.edit().putString("filament", f.id).apply()
                                showFilaments = false
                            })
                            Column(Modifier.weight(1f)) {
                                Text(f.zh, fontSize = 13.sp)
                                val kind = f.values["filament_type"]?.optString(0)?.ifBlank { null } ?: f.name
                                Text(
                                    "$kind · 喷嘴 ${temp}℃ · 热床 ${bed}℃",
                                    fontSize = 10.sp, color = Muted, maxLines = 1
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showFilaments = false }) { Text("关闭") } }
        )
    }

    if (showParams) {
        ParamsDialog(
            items = params,
            overrides = overrides,
            onSet = { k, v ->
                val next = LinkedHashMap(overrides)
                next[k] = v
                overrides = next
                if (presetId.isNotEmpty()) Params.saveOverrides(prefs, presetId, next)
            },
            onClear = { k ->
                val next = LinkedHashMap(overrides)
                next.remove(k)
                overrides = next
                if (presetId.isNotEmpty()) Params.saveOverrides(prefs, presetId, next)
            },
            onClearAll = {
                overrides = emptyMap()
                if (presetId.isNotEmpty()) Params.saveOverrides(prefs, presetId, emptyMap())
            },
            onClose = { showParams = false }
        )
    }

    val pc = plateChoices
    if (pc != null) {
        val groups = pc.groupBy { it.plate }.toSortedMap()
        AlertDialog(
            onDismissRequest = { plateChoices = null },
            confirmButton = {
                TextButton(onClick = {
                    plateChoices = null
                    applyParts(pc)
                    fileName = fileName + "（全部 ${pc.size} 件）"
                }) { Text("全部 ${pc.size} 件") }
            },
            dismissButton = { TextButton(onClick = { plateChoices = null }) { Text("取消") } },
            title = { Text("这个文件有 ${groups.size} 盘") },
            text = {
                Column {
                    Text("选一盘来切（3MF 工程文件里各盘是分开摆的）：", fontSize = 12.sp, color = Muted)
                    Spacer(Modifier.height(5.dp))
                    groups.forEach { (no, list) ->
                        TextButton(onClick = {
                            plateChoices = null
                            applyParts(list)
                            fileName = fileName + "（第 $no 盘）"
                        }) {
                            Text("第 $no 盘 · ${list.size} 件 · 最高 ${"%.0f".format(list.maxOf { it.sizeZ })}mm")
                        }
                    }
                }
            }
        )
    }

    if (errorMsg != null) {
        AlertDialog(
            onDismissRequest = { errorMsg = null },
            confirmButton = { TextButton(onClick = { errorMsg = null }) { Text("知道了") } },
            title = { Text("出问题了") },
            text = { Text(errorMsg!!) }
        )
    }

    if (showSettings) {
        var input by remember { mutableStateOf(printerUrl) }
        var inputLan by remember { mutableStateOf(printerAlt) }
        var gpuOn by remember { mutableStateOf(useGpu) }
        AlertDialog(
            onDismissRequest = { showSettings = false },
            confirmButton = {
                TextButton(onClick = {
                    printerUrl = input.trim()
                    printerAlt = inputLan.trim()
                    prefs.edit().putString("printer", printerUrl)
                        .putString("printerLan", printerAlt).apply()
                    useGpu = gpuOn
                    prefs.edit().putBoolean("gpu", gpuOn).apply()
                    showSettings = false
                }) { Text("保存") }
            },
            dismissButton = { TextButton(onClick = { showSettings = false }) { Text("取消") } },
            title = { Text("设置") },
            text = {
                Column {
                    Text("外网地址（Moonraker）", fontSize = 12.sp, color = Muted)
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = input, onValueChange = { input = it },
                        placeholder = { Text("http://外网地址", fontSize = 13.sp) },
                        singleLine = true
                    )
                    Spacer(Modifier.height(10.dp))
                    Text("内网地址（可选，优先走内网，推送失败自动退回外网）", fontSize = 12.sp, color = Muted)
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = inputLan, onValueChange = { inputLan = it },
                        placeholder = { Text("内网填这里", fontSize = 13.sp) },
                        singleLine = true
                    )
                    Spacer(Modifier.height(10.dp))
                    Text("留空就只做本地切片，不上传。主程序里配好的地址会自动带过来。", fontSize = 11.sp, color = Muted)
                    Spacer(Modifier.height(14.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("GPU 渲染", fontSize = 13.sp)
                            Text("关掉会用软件光栅器兜底（更卡）", fontSize = 10.sp, color = Muted)
                        }
                        Switch(checked = gpuOn, onCheckedChange = { gpuOn = it })
                    }
                    Spacer(Modifier.height(14.dp))
                    Text("配色主题", fontSize = 13.sp)
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Themes.all.forEach { sc ->
                            val on = Themes.current.id == sc.id
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (on) Color(sc.accent) else Panel2)
                                    .clickable { Themes.select(context, sc) }
                                    .padding(vertical = 8.dp)
                            ) {
                                Box(
                                    Modifier
                                        .size(22.dp)
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(Color(sc.bg))
                                        .border(1.dp, Color(sc.bed), RoundedCornerShape(6.dp))
                                ) {
                                    Box(
                                        Modifier
                                            .align(Alignment.TopStart)
                                            .padding(3.dp)
                                            .size(7.dp)
                                            .clip(CircleShape)
                                            .background(Color(sc.accent))
                                    )
                                }
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    sc.name, fontSize = 10.sp,
                                    color = if (on) Color(sc.bg) else TextMain
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Text("床面颜色跟着主题走，和模型自动拉开对比。", fontSize = 10.sp, color = Muted)
                }
            }
        )
    }
}

@Composable
private fun PreviewTab(label: String, active: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(if (active) Accent else ChipBg)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp)
    ) {
        Text(label, fontSize = 11.sp, color = if (active) Color(0xFF1A0F08) else Muted)
    }
}

/** 软件渲染兜底画布：手势和 GPU 模式一致（按住模型拖动摆盘） */
@Composable
private fun SoftwareCanvas(
    bitmap: android.graphics.Bitmap?,
    objects: List<PlateObject>,
    cam: Camera,
    showPreview: Boolean,
    size: IntSize,
    totalFaces: Int,
    onPick: (Int) -> Unit,
    onDrag: (Int, Float, Float) -> Unit,
    onCamChange: () -> Unit
) {
    Box(Modifier.fillMaxSize()) {
        bitmap?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize()) }
        Box(
            Modifier
                .fillMaxSize()
                .pointerInput(showPreview, totalFaces) {
                    awaitEachGesture {
                        val first = awaitFirstDown(requireUnconsumed = false)
                        val (rw, rh) = renderDims(size, totalFaces)
                        val k = rw.toFloat() / size.width.coerceAtLeast(1)
                        var grabbed = -1
                        if (!showPreview && objects.isNotEmpty() && size.width > 8) {
                            grabbed = Renderer.pick(rw, rh, cam, objects, first.position.x * k, first.position.y * k)
                            if (grabbed >= 0) onPick(grabbed)
                        }
                        var moved = false
                        var lastX = first.position.x
                        var lastY = first.position.y
                        do {
                            val event = awaitPointerEvent()
                            val pressed = event.changes.filter { it.pressed }
                            if (pressed.size >= 2) {
                                moved = true
                                grabbed = -1
                                val a = pressed[0]; val b = pressed[1]
                                val pd = (a.previousPosition - b.previousPosition).getDistance()
                                val cd = (a.position - b.position).getDistance()
                                if (pd > 2f && cd > 2f) cam.zoom = (cam.zoom * (cd / pd)).coerceIn(0.3f, 10f)
                                val pang = atan2((b.previousPosition.y - a.previousPosition.y).toDouble(), (b.previousPosition.x - a.previousPosition.x).toDouble())
                                val cang = atan2((b.position.y - a.position.y).toDouble(), (b.position.x - a.position.x).toDouble())
                                var deg = Math.toDegrees(cang - pang).toFloat()
                                if (deg > 180f) deg -= 360f
                                if (deg < -180f) deg += 360f
                                cam.yaw -= deg
                                cam.panX += ((a.position.x - a.previousPosition.x) + (b.position.x - b.previousPosition.x)) / 2f
                                cam.panY += ((a.position.y - a.previousPosition.y) + (b.position.y - b.previousPosition.y)) / 2f
                                onCamChange()
                                event.changes.forEach { it.consume() }
                            } else if (pressed.size == 1) {
                                val p = pressed[0]
                                val dx = p.position.x - lastX
                                val dy = p.position.y - lastY
                                if (abs(dx) + abs(dy) > 2f) moved = true
                                if (moved && size.width > 8) {
                                    if (grabbed >= 0) {
                                        val vp = GlMath.mvp(cam, rw, rh)
                                        val a = GlMath.bedAt(vp, rw, rh, lastX * k, lastY * k)
                                        val b = GlMath.bedAt(vp, rw, rh, p.position.x * k, p.position.y * k)
                                        if (a != null && b != null) onDrag(grabbed, b[0] - a[0], b[1] - a[1])
                                    } else {
                                        cam.yaw -= dx * 0.32f
                                        cam.pitch = (cam.pitch - dy * 0.2f).coerceIn(6f, 86f)
                                        onCamChange()
                                    }
                                }
                                lastX = p.position.x; lastY = p.position.y
                                p.consume()
                            }
                        } while (event.changes.any { it.pressed })
                        if (!moved && !showPreview && objects.isNotEmpty() && size.width > 8) {
                            onPick(Renderer.pick(rw, rh, cam, objects, first.position.x * k, first.position.y * k))
                        }
                    }
                }
        )
    }
}

@Composable
private fun CompactButton(label: String, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        shape = RoundedCornerShape(10.dp),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
        colors = ButtonDefaults.buttonColors(containerColor = Panel2, contentColor = TextMain)
    ) { Text(label, fontSize = 13.sp) }
}

@Composable
private fun SmallAction(label: String, onClick: () -> Unit) {
    Box(
        Modifier
            .background(ChipBg, RoundedCornerShape(8.dp))
            .clip(RoundedCornerShape(8.dp))
    ) {
        TextButton(onClick = onClick, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)) {
            Text(label, fontSize = 10.sp, color = Muted)
        }
    }
}

@Composable
private fun SliderRow(label: String, valueText: String, content: @Composable () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontSize = 12.sp, color = Muted, modifier = Modifier.width(44.dp))
        Box(Modifier.weight(1f)) { content() }
        Text(valueText, fontSize = 12.sp, color = TextMain, modifier = Modifier.width(58.dp), textAlign = TextAlign.End)
    }
}

@Composable
private fun StatCell(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier) {
        Text(label, fontSize = 10.sp, color = Muted)
        Text(value, fontSize = 15.sp, color = TextMain, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun sliderColors() = SliderDefaults.colors(
    thumbColor = Accent, activeTrackColor = Accent, inactiveTrackColor = Line
)

/** 粗判是不是局域网/本机地址，只用于把老版本存反的两个地址换回来 */
private fun isPrivate(url: String): Boolean {
    val h = url.trim().removePrefix("http://").removePrefix("https://")
        .substringBefore('/').substringBefore(':').lowercase()
    if (h == "localhost") return true
    if (h.startsWith("192.168.") || h.startsWith("10.") || h.startsWith("127.")) return true
    if (h.startsWith("172.")) {
        val seg = h.split('.').getOrNull(1)?.toIntOrNull() ?: 0
        return seg in 16..31
    }
    return false
}

private fun shareFile(context: Context, file: File) {
    try {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/x-gcode"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "分享 G-code"))
    } catch (t: Throwable) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        cm.setPrimaryClip(android.content.ClipData.newPlainText("gcode", file.absolutePath))
    }
}

object Moonraker {
    /** 先走主地址，连不上再走备选地址（内网优先时备选就是外网） */
    fun sendWithFallback(primary: String, alt: String, file: File): String {
        val r = send(primary, file)
        if (!r.startsWith("推送失败") || alt.isBlank() || alt == primary) return r
        val r2 = send(alt, file)
        return if (r2.startsWith("推送失败")) r2 else r2 + "（已改用备用地址）"
    }

    fun send(baseUrl: String, file: File): String {
        return try {
            val base = baseUrl.trim().trimEnd('/').let { if (it.startsWith("http")) it else "http://$it" }
            val boundary = "----arco${System.currentTimeMillis()}"
            val conn = java.net.URL("$base/server/files/upload").openConnection() as java.net.HttpURLConnection
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            conn.connectTimeout = 8000
            conn.readTimeout = 20000
            conn.outputStream.use { out ->
                fun field(name: String, value: String) {
                    out.write("--$boundary\r\nContent-Disposition: form-data; name=\"$name\"\r\n\r\n$value\r\n".toByteArray())
                }
                field("root", "gcodes")
                out.write("--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"${file.name}\"\r\nContent-Type: application/octet-stream\r\n\r\n".toByteArray())
                file.inputStream().use { it.copyTo(out) }
                out.write("\r\n--$boundary--\r\n".toByteArray())
            }
            val code = conn.responseCode
            if (code !in 200..299) return "上传失败：HTTP $code"
            val start = java.net.URL("$base/printer/print/start?filename=${java.net.URLEncoder.encode(file.name, "UTF-8")}")
                .openConnection() as java.net.HttpURLConnection
            start.requestMethod = "POST"
            start.doOutput = true
            start.outputStream.use { it.write(ByteArray(0)) }
            if (start.responseCode in 200..299) "已推送到打印机：${file.name}"
            else "已上传，启动打印失败：HTTP ${start.responseCode}"
        } catch (t: Throwable) {
            "推送失败：${t.message}"
        }
    }
}
