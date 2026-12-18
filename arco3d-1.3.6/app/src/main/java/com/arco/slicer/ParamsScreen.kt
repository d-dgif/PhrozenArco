package com.arco.slicer

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

/** 全量参数面板：搜索 + 分类 + 逐项编辑，改过的值会喂给切片内核 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ParamsDialog(
    items: List<ParamItem>,
    overrides: Map<String, String>,
    onSet: (String, String) -> Unit,
    onClear: (String) -> Unit,
    onClearAll: () -> Unit,
    onClose: () -> Unit
) {
    var query by remember { mutableStateOf("") }
    var group by remember { mutableStateOf("all") }
    var onlyChanged by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<ParamItem?>(null) }

    val shown = remember(query, group, onlyChanged, overrides, items) {
        items.filter { it ->
            (group == "all" || it.group == group) &&
                (!onlyChanged || overrides.containsKey(it.key)) &&
                (query.isBlank() || it.title.contains(query, true) || it.key.contains(query, true))
        }
    }

    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(color = Bg, modifier = Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize()) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("工艺参数", fontSize = 18.sp, fontWeight = FontWeight.Bold)
                        Text(
                            "${items.size} 项 · 已改 ${overrides.size} 项",
                            fontSize = 11.sp, color = Muted
                        )
                    }
                    if (overrides.isNotEmpty()) {
                        TextButton(onClick = onClearAll) { Text("全部恢复", fontSize = 12.sp, color = Accent) }
                    }
                    IconButton(onClick = onClose) {
                        Icon(Icons.Filled.Close, contentDescription = "关闭", tint = TextMain)
                    }
                }

                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("搜索名称或参数键，如 填充 / seam", fontSize = 12.sp) },
                    leadingIcon = { Icon(Icons.Filled.Search, null, tint = Muted) },
                    singleLine = true,
                    textStyle = androidx.compose.ui.text.TextStyle(fontSize = 13.sp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = Panel, unfocusedContainerColor = Panel,
                        focusedBorderColor = Line, unfocusedBorderColor = Line
                    ),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)
                )

                Spacer(Modifier.height(6.dp))
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    item {
                        FilterChip(
                            selected = group == "all" && !onlyChanged,
                            onClick = { group = "all"; onlyChanged = false },
                            label = { Text("全部", fontSize = 11.sp) }
                        )
                    }
                    item {
                        FilterChip(
                            selected = onlyChanged,
                            onClick = { onlyChanged = !onlyChanged },
                            label = { Text("只看改过", fontSize = 11.sp) }
                        )
                    }
                    items(Params.groups) { (id, name) ->
                        FilterChip(
                            selected = group == id,
                            onClick = { group = id },
                            label = { Text(name, fontSize = 11.sp) }
                        )
                    }
                }

                LazyColumn(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                    val pages = LinkedHashMap<String, MutableList<ParamItem>>()
                    shown.forEach { p ->
                        pages.getOrPut(p.page.ifBlank { "其他" }) { ArrayList() }.add(p)
                    }
                    pages.forEach { (pageName, list) ->
                        item(key = "h:" + pageName) {
                            Text(
                                pageName,
                                fontSize = 11.sp,
                                color = Accent,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.padding(top = 12.dp, bottom = 4.dp)
                            )
                        }
                        items(list, key = { it.key }) { p ->
                        val changed = overrides.containsKey(p.key)
                        val value = overrides[p.key]
                            ?: if (p.type == "list") Params.prettyList(p.def) else p.def
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable { editing = p }
                                .padding(vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    p.title,
                                    fontSize = 13.sp,
                                    color = if (changed) Accent else TextMain
                                )
                                Text(p.key, fontSize = 9.sp, color = Color(0xFF5C6673), maxLines = 1)
                            }
                            Text(
                                p.displayOf(value).ifBlank { "—" },
                                fontSize = 12.sp,
                                color = if (changed) Accent else Muted,
                                modifier = Modifier.widthIn(max = 130.dp),
                                maxLines = 1
                            )
                        }
                        Box(Modifier.fillMaxWidth().height(1.dp).background(Line))
                        }
                    }
                }
            }
        }
    }

    val edit = editing
    if (edit != null) {
        ParamEditDialog(
            item = edit,
            current = overrides[edit.key] ?: edit.def,
            changed = overrides.containsKey(edit.key),
            onSave = { v -> onSet(edit.key, v); editing = null },
            onReset = { onClear(edit.key); editing = null },
            onDismiss = { editing = null }
        )
    }
}

@Composable
private fun ParamEditDialog(
    item: ParamItem,
    current: String,
    changed: Boolean,
    onSave: (String) -> Unit,
    onReset: () -> Unit,
    onDismiss: () -> Unit
) {
    val isPercent = item.type == "percent"
    var text by remember {
        mutableStateOf(
            when {
                isPercent -> current.removeSuffix("%")
                item.type == "list" -> Params.prettyList(current)
                else -> current
            }
        )
    }
    var bool by remember { mutableStateOf(current == "1") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(item.title, fontSize = 16.sp) },
        text = {
            Column {
                Text(item.key, fontSize = 10.sp, color = Muted)
                Spacer(Modifier.height(10.dp))
                when {
                    item.type == "bool" -> {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Switch(checked = bool, onCheckedChange = { bool = it })
                            Spacer(Modifier.width(10.dp))
                            Text(if (bool) "开启 (1)" else "关闭 (0)", fontSize = 13.sp)
                        }
                    }

                    item.type == "enum" && item.options.isNotEmpty() -> {
                        Column(Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState())) {
                            item.options.forEachIndexed { idx, opt ->
                                val lab = item.optionLabels.getOrNull(idx) ?: opt
                                Row(
                                    Modifier.fillMaxWidth().clickable { text = opt }.padding(vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    RadioButton(selected = text == opt, onClick = { text = opt })
                                    Column {
                                        Text(lab, fontSize = 13.sp)
                                        if (lab != opt) Text(opt, fontSize = 9.sp, color = Muted)
                                    }
                                }
                            }
                        }
                    }

                    else -> {
                        OutlinedTextField(
                            value = text,
                            onValueChange = { text = it },
                            singleLine = true,
                            suffix = if (isPercent) ({ Text("%", fontSize = 12.sp) }) else null,
                            keyboardOptions = KeyboardOptions(
                                keyboardType = if (item.type == "str" || item.type == "list")
                                    KeyboardType.Text else KeyboardType.Number
                            ),
                            textStyle = androidx.compose.ui.text.TextStyle(fontSize = 14.sp)
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    "默认值：" + item.displayOf(
                        if (item.type == "list") Params.prettyList(item.def) else item.def
                    ).ifBlank { "空" },
                    fontSize = 11.sp, color = Muted
                )
            }
        },
        confirmButton = {
            TextButton(onClick = {
                when {
                    item.type == "bool" -> onSave(if (bool) "1" else "0")
                    isPercent -> onSave(text.trim().removeSuffix("%") + "%")
                    else -> onSave(text.trim())
                }
            }) { Text("保存") }
        },
        dismissButton = {
            Row {
                if (changed) TextButton(onClick = onReset) { Text("恢复默认", fontSize = 12.sp, color = Muted) }
                TextButton(onClick = onDismiss) { Text("取消", fontSize = 12.sp) }
            }
        }
    )
}
