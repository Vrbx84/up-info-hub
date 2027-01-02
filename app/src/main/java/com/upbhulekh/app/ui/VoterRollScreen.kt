package com.upbhulekh.app.ui

import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.upbhulekh.app.data.HindiMatcher
import com.upbhulekh.app.data.VoterAc
import com.upbhulekh.app.data.VoterCaptcha
import com.upbhulekh.app.data.VoterCaptchaException
import com.upbhulekh.app.data.VoterDistrict
import com.upbhulekh.app.data.VoterLanguage
import com.upbhulekh.app.data.VoterPart
import com.upbhulekh.app.data.VoterRollApi
import com.upbhulekh.app.data.VoterRollType
import com.upbhulekh.app.data.VoterState
import com.upbhulekh.app.ui.theme.GlassCard
import com.upbhulekh.app.ui.theme.GlassDialog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Calendar

private const val MAX_PARTS_PER_REQUEST = 10

private data class SavedVoterPdf(
    val fileName: String,
    val uri: Uri,
    val sizeBytes: Int
)

private enum class VoterPicker {
    NONE, STATE, DISTRICT, AC, YEAR, ROLL_TYPE, LANGUAGE, PARTS
}

private fun formatBiLabel(hi: String, en: String): String = when {
    hi.isNotBlank() && en.isNotBlank() && !hi.equals(en, ignoreCase = true) -> "$hi ($en)"
    hi.isNotBlank() -> hi
    else -> en
}

/**
 * 100% native ECI Electoral Roll (मतदाता सूची) screen:
 * State -> District -> Assembly Constituency -> Year -> Roll Type -> Language -> Part(s)
 * -> In-app Captcha -> Encrypted PDF generation & download -> Open in-app via [PdfViewerScreen].
 */
@Composable
fun VoterRollScreen(
    onBack: () -> Unit,
    onOpenWeb: (String, String) -> Unit,
    onOpenPdf: (String, Uri) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val currentYear = remember { Calendar.getInstance().get(Calendar.YEAR) }
    val yearOptions = remember(currentYear) { (currentYear downTo (currentYear - 3)).toList() }

    var states by remember { mutableStateOf<List<VoterState>>(emptyList()) }
    var districts by remember { mutableStateOf<List<VoterDistrict>>(emptyList()) }
    var acs by remember { mutableStateOf<List<VoterAc>>(emptyList()) }
    var rollTypes by remember { mutableStateOf<List<VoterRollType>>(emptyList()) }
    var languages by remember { mutableStateOf<List<VoterLanguage>>(emptyList()) }
    var parts by remember { mutableStateOf<List<VoterPart>>(emptyList()) }

    var selectedState by remember { mutableStateOf<VoterState?>(null) }
    var selectedDistrict by remember { mutableStateOf<VoterDistrict?>(null) }
    var selectedAc by remember { mutableStateOf<VoterAc?>(null) }
    var selectedYear by remember { mutableIntStateOf(currentYear) }
    var selectedRollType by remember { mutableStateOf<VoterRollType?>(null) }
    var selectedLanguage by remember { mutableStateOf<VoterLanguage?>(null) }
    var selectedPartNumbers by remember { mutableStateOf<Set<Int>>(emptySet()) }

    var captcha by remember { mutableStateOf<VoterCaptcha?>(null) }
    var captchaText by remember { mutableStateOf("") }

    var activePicker by remember { mutableStateOf(VoterPicker.NONE) }
    var loadingLabel by remember { mutableStateOf<String?>(null) }
    var captchaLoading by remember { mutableStateOf(false) }
    var downloading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var savedPdfs by remember { mutableStateOf<List<SavedVoterPdf>>(emptyList()) }

    var districtsJob by remember { mutableStateOf<Job?>(null) }
    var acsJob by remember { mutableStateOf<Job?>(null) }
    var rollsJob by remember { mutableStateOf<Job?>(null) }
    var langPartsJob by remember { mutableStateOf<Job?>(null) }
    var captchaJob by remember { mutableStateOf<Job?>(null) }
    var downloadJob by remember { mutableStateOf<Job?>(null) }

    fun loadCaptcha() {
        captchaJob?.cancel()
        captchaJob = scope.launch {
            captchaLoading = true
            captchaText = ""
            try {
                captcha = VoterRollApi.fetchCaptcha()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = "कैप्चा लोड नहीं हुआ: ${e.message ?: "दोबारा प्रयास करें।"}"
            } finally {
                captchaLoading = false
            }
        }
    }

    fun loadLanguagesAndParts(state: VoterState, ac: VoterAc, roll: VoterRollType, year: Int) {
        langPartsJob?.cancel()
        languages = emptyList()
        parts = emptyList()
        selectedLanguage = null
        selectedPartNumbers = emptySet()
        langPartsJob = scope.launch {
            loadingLabel = "भाषा और मतदान केंद्र सूची लोड हो रही है..."
            error = null
            try {
                val langs = VoterRollApi.fetchLanguages(state.code, ac.acNumber, roll)
                languages = langs
                val defaultLang = langs.firstOrNull { it.code.equals("HIN", ignoreCase = true) }
                    ?: langs.firstOrNull()
                selectedLanguage = defaultLang

                val partList = VoterRollApi.fetchParts(state.code, ac.acNumber, roll, year)
                parts = partList
                if (captcha == null && defaultLang != null && partList.isNotEmpty()) {
                    loadCaptcha()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: "भाषा/मतदान केंद्र सूची लोड नहीं हुई।"
            } finally {
                loadingLabel = null
            }
        }
    }

    fun loadRollTypes(state: VoterState, year: Int, allowYearFallback: Boolean) {
        rollsJob?.cancel()
        langPartsJob?.cancel()
        rollTypes = emptyList()
        selectedRollType = null
        languages = emptyList()
        selectedLanguage = null
        parts = emptyList()
        selectedPartNumbers = emptySet()
        rollsJob = scope.launch {
            loadingLabel = "वोटर लिस्ट प्रकार लोड हो रहे हैं..."
            error = null
            try {
                var list = VoterRollApi.fetchRollTypes(state.code, year)
                var effectiveYear = year
                if (list.isEmpty() && allowYearFallback && year > currentYear - 3) {
                    val prev = year - 1
                    val prevList = VoterRollApi.fetchRollTypes(state.code, prev)
                    if (prevList.isNotEmpty()) {
                        list = prevList
                        effectiveYear = prev
                    }
                }
                selectedYear = effectiveYear
                rollTypes = list
                val defaultRoll = list.firstOrNull()
                selectedRollType = defaultRoll
                val ac = selectedAc
                if (defaultRoll != null && ac != null) {
                    loadLanguagesAndParts(state, ac, defaultRoll, effectiveYear)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: "वोटर लिस्ट प्रकार लोड नहीं हुए।"
            } finally {
                loadingLabel = null
            }
        }
    }

    fun loadDistricts(state: VoterState) {
        districtsJob?.cancel()
        acsJob?.cancel()
        districts = emptyList()
        selectedDistrict = null
        acs = emptyList()
        selectedAc = null
        languages = emptyList()
        selectedLanguage = null
        parts = emptyList()
        selectedPartNumbers = emptySet()
        districtsJob = scope.launch {
            loadingLabel = "जिले लोड हो रहे हैं..."
            error = null
            try {
                districts = VoterRollApi.fetchDistricts(state.code)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: "जिला सूची लोड नहीं हुई।"
            } finally {
                loadingLabel = null
            }
        }
    }

    fun loadAcs(district: VoterDistrict) {
        acsJob?.cancel()
        langPartsJob?.cancel()
        acs = emptyList()
        selectedAc = null
        languages = emptyList()
        selectedLanguage = null
        parts = emptyList()
        selectedPartNumbers = emptySet()
        acsJob = scope.launch {
            loadingLabel = "विधानसभा क्षेत्र लोड हो रहे हैं..."
            error = null
            try {
                acs = VoterRollApi.fetchAcs(district.code)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: "विधानसभा सूची लोड नहीं हुई।"
            } finally {
                loadingLabel = null
            }
        }
    }

    LaunchedEffect(Unit) {
        loadingLabel = "राज्य सूची लोड हो रही है..."
        error = null
        try {
            val loaded = VoterRollApi.fetchStates()
            states = loaded
            val up = loaded.firstOrNull { it.code.equals("S24", ignoreCase = true) }
                ?: loaded.firstOrNull()
            if (up != null) {
                selectedState = up
                loadDistricts(up)
                loadRollTypes(up, selectedYear, allowYearFallback = true)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = "राज्य सूची लोड नहीं हुई: ${e.message ?: "इंटरनेट जांचें।"}"
        } finally {
            loadingLabel = null
        }
    }

    val isBusy = loadingLabel != null || downloading
    val canDownload = !downloading &&
        selectedState != null &&
        selectedDistrict != null &&
        selectedAc != null &&
        selectedRollType != null &&
        selectedLanguage != null &&
        selectedPartNumbers.isNotEmpty() &&
        captcha != null &&
        captchaText.isNotBlank()

    Scaffold(
        containerColor = Color.Transparent,
        topBar = { AppBar("मतदाता सूची (वोटर लिस्ट)", onBack) }
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            GlassCard(Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp)) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "पूरी प्रक्रिया ऐप के अंदर ही: राज्य, जिला, विधानसभा, भाग (Part) चुनें, कैप्चा भरें और सीधे वोटर लिस्ट PDF डाउनलोड करें।",
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    SelectField(
                        label = "राज्य (State)",
                        value = selectedState?.let { formatBiLabel(it.nameHi, it.nameEn) }
                            ?: "राज्य चुनें",
                        enabled = states.isNotEmpty() && !downloading,
                        onClick = { activePicker = VoterPicker.STATE }
                    )

                    SelectField(
                        label = "जिला (District)",
                        value = selectedDistrict?.let { formatBiLabel(it.nameHi, it.nameEn) }
                            ?: if (districts.isEmpty()) "पहले राज्य चुनें / लोड हो रहा है..." else "जिला चुनें",
                        enabled = districts.isNotEmpty() && !downloading,
                        onClick = { activePicker = VoterPicker.DISTRICT }
                    )

                    SelectField(
                        label = "विधानसभा क्षेत्र (Assembly Constituency)",
                        value = selectedAc?.let { "${it.acNumber} - ${formatBiLabel(it.nameHi, it.nameEn)}" }
                            ?: if (selectedDistrict == null) "पहले जिला चुनें" else "विधानसभा चुनें",
                        enabled = acs.isNotEmpty() && !downloading,
                        onClick = { activePicker = VoterPicker.AC }
                    )

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Column(Modifier.weight(0.38f)) {
                            SelectField(
                                label = "वर्ष (Year)",
                                value = selectedYear.toString(),
                                enabled = selectedState != null && !downloading,
                                onClick = { activePicker = VoterPicker.YEAR }
                            )
                        }
                        Column(Modifier.weight(0.62f)) {
                            SelectField(
                                label = "सूची प्रकार (Roll Type)",
                                value = selectedRollType?.displayName
                                    ?: if (selectedState == null) "पहले राज्य चुनें" else "उपलब्ध नहीं",
                                enabled = rollTypes.isNotEmpty() && !downloading,
                                onClick = { activePicker = VoterPicker.ROLL_TYPE }
                            )
                        }
                    }

                    SelectField(
                        label = "भाषा (Language)",
                        value = selectedLanguage?.let { "${it.label} (${it.code})" }
                            ?: if (selectedAc == null || selectedRollType == null) "पहले विधानसभा चुनें" else "भाषा चुनें",
                        enabled = languages.isNotEmpty() && !downloading,
                        onClick = { activePicker = VoterPicker.LANGUAGE }
                    )

                    SelectField(
                        label = "भाग संख्या / मतदान केंद्र (अधिकतम $MAX_PARTS_PER_REQUEST)",
                        value = when {
                            selectedPartNumbers.isEmpty() ->
                                if (parts.isEmpty()) "पहले विधानसभा और सूची प्रकार चुनें"
                                else "भाग चुनें (${parts.size} उपलब्ध)"
                            selectedPartNumbers.size == 1 -> {
                                val num = selectedPartNumbers.first()
                                val name = parts.firstOrNull { it.partNumber == num }?.partName.orEmpty()
                                if (name.isNotBlank()) "भाग $num - $name" else "भाग $num"
                            }
                            else -> "चुने गए भाग: ${selectedPartNumbers.sorted().joinToString(", ")} (${selectedPartNumbers.size}/$MAX_PARTS_PER_REQUEST)"
                        },
                        enabled = parts.isNotEmpty() && !downloading,
                        onClick = { activePicker = VoterPicker.PARTS }
                    )

                    if (selectedPartNumbers.isNotEmpty()) {
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                "चुने गए भाग: ${selectedPartNumbers.size}/$MAX_PARTS_PER_REQUEST",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary
                            )
                            TextButton(
                                enabled = !downloading,
                                onClick = { selectedPartNumbers = emptySet() }
                            ) {
                                Text("सभी हटाएं", fontSize = 12.sp)
                            }
                        }
                    }
                }
            }

            if (selectedAc != null && selectedRollType != null && selectedLanguage != null) {
                GlassCard(Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp)) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        CaptchaField(
                            imageBytes = captcha?.imageBytes,
                            value = captchaText,
                            onValueChange = { captchaText = it.take(10) },
                            onRefresh = { loadCaptcha() }
                        )
                        if (captchaLoading) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                                Text("नया कैप्चा लोड हो रहा है...", fontSize = 12.sp)
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                enabled = canDownload,
                                onClick = {
                                    val st = selectedState ?: return@Button
                                    val dist = selectedDistrict ?: return@Button
                                    val ac = selectedAc ?: return@Button
                                    val roll = selectedRollType ?: return@Button
                                    val lang = selectedLanguage ?: return@Button
                                    val cap = captcha ?: return@Button
                                    val pickedParts = selectedPartNumbers.sorted()

                                    downloadJob?.cancel()
                                    downloadJob = scope.launch {
                                        downloading = true
                                        error = null
                                        statusMessage = null
                                        try {
                                            val results = VoterRollApi.downloadRollPdfs(
                                                stateCode = st.code,
                                                districtCode = dist.code,
                                                acNumber = ac.acNumber,
                                                roll = roll,
                                                langCode = lang.code,
                                                partNumbers = pickedParts,
                                                captchaId = cap.id,
                                                captchaText = captchaText
                                            )
                                            val savedList = withContext(Dispatchers.IO) {
                                                results.map { pdf ->
                                                    val uri = KhatauniPdf.saveToDownloads(
                                                        context,
                                                        pdf.fileName
                                                    ) { out -> out.write(pdf.bytes) }
                                                    SavedVoterPdf(pdf.fileName, uri, pdf.bytes.size)
                                                }
                                            }
                                            savedPdfs = savedList
                                            statusMessage = "${savedList.size} PDF Downloads में सेव हो गई।"
                                            captchaText = ""
                                            loadCaptcha()
                                            Toast.makeText(
                                                context,
                                                statusMessage,
                                                Toast.LENGTH_SHORT
                                            ).show()
                                            if (savedList.size == 1) {
                                                val only = savedList.first()
                                                onOpenPdf(only.fileName, only.uri)
                                            }
                                        } catch (e: CancellationException) {
                                            throw e
                                        } catch (e: VoterCaptchaException) {
                                            error = e.message
                                            captchaText = ""
                                            loadCaptcha()
                                        } catch (e: Exception) {
                                            error = e.message ?: "PDF डाउनलोड नहीं हुई।"
                                            captchaText = ""
                                            loadCaptcha()
                                        } finally {
                                            downloading = false
                                        }
                                    }
                                },
                                modifier = Modifier.weight(1f)
                            ) {
                                Text(
                                    if (downloading) "डाउनलोड हो रहा है..." else "PDF डाउनलोड करें",
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            OutlinedButton(
                                onClick = {
                                    onOpenWeb("वोटर पोर्टल (ECI)", VoterRollApi.PORTAL_URL)
                                }
                            ) {
                                Text("वेबसाइट")
                            }
                        }
                    }
                }
            } else {
                OutlinedButton(
                    onClick = { onOpenWeb("वोटर पोर्टल (ECI)", VoterRollApi.PORTAL_URL) },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("आधिकारिक वेबसाइट खोलें (voters.eci.gov.in)")
                }
            }

            if (isBusy) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    Text(
                        if (downloading) "ECI से वोटर लिस्ट PDF तैयार व डाउनलोड हो रही है..."
                        else loadingLabel.orEmpty(),
                        fontSize = 13.sp
                    )
                }
            }

            error?.let {
                Text(it, color = MaterialTheme.colorScheme.error, fontSize = 13.sp)
            }

            statusMessage?.let {
                Text(it, color = MaterialTheme.colorScheme.primary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }

            if (savedPdfs.isNotEmpty()) {
                GlassCard(Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp)) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            "डाउनलोड की गई मतदाता सूची PDF",
                            fontWeight = FontWeight.Bold,
                            fontSize = 16.sp,
                            color = MaterialTheme.colorScheme.primary
                        )
                        savedPdfs.forEach { pdf ->
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(Modifier.weight(1f).padding(end = 8.dp)) {
                                    Text(
                                        pdf.fileName,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        "${(pdf.sizeBytes / 1024).coerceAtLeast(1)} KB • Downloads",
                                        fontSize = 11.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Button(onClick = { onOpenPdf(pdf.fileName, pdf.uri) }) {
                                    Text("खोलें", fontSize = 13.sp)
                                }
                            }
                        }
                    }
                }
            }

            Text(
                "नोट: एक बार में अधिकतम $MAX_PARTS_PER_REQUEST भाग (Part) की PDF डाउनलोड की जा सकती है। " +
                    "डेटा स्रोत: voters.eci.gov.in (भारत निर्वाचन आयोग)",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(16.dp))
        }
    }

    when (activePicker) {
        VoterPicker.NONE -> Unit
        VoterPicker.STATE -> PickerDialog(
            title = "राज्य चुनें",
            items = states,
            label = { formatBiLabel(it.nameHi, it.nameEn) },
            onDismiss = { activePicker = VoterPicker.NONE },
            onPick = { picked ->
                activePicker = VoterPicker.NONE
                if (picked.code != selectedState?.code) {
                    selectedState = picked
                    captcha = null
                    captchaText = ""
                    savedPdfs = emptyList()
                    statusMessage = null
                    loadDistricts(picked)
                    loadRollTypes(picked, selectedYear, allowYearFallback = true)
                }
            }
        )
        VoterPicker.DISTRICT -> PickerDialog(
            title = "जिला चुनें",
            items = districts,
            label = { formatBiLabel(it.nameHi, it.nameEn) },
            onDismiss = { activePicker = VoterPicker.NONE },
            onPick = { picked ->
                activePicker = VoterPicker.NONE
                if (picked.code != selectedDistrict?.code) {
                    selectedDistrict = picked
                    captchaText = ""
                    savedPdfs = emptyList()
                    statusMessage = null
                    loadAcs(picked)
                }
            }
        )
        VoterPicker.AC -> PickerDialog(
            title = "विधानसभा क्षेत्र चुनें",
            items = acs,
            label = { "${it.acNumber} - ${formatBiLabel(it.nameHi, it.nameEn)}" },
            onDismiss = { activePicker = VoterPicker.NONE },
            onPick = { picked ->
                activePicker = VoterPicker.NONE
                selectedAc = picked
                savedPdfs = emptyList()
                statusMessage = null
                val st = selectedState
                val roll = selectedRollType
                if (st != null && roll != null) {
                    loadLanguagesAndParts(st, picked, roll, selectedYear)
                }
            }
        )
        VoterPicker.YEAR -> PickerDialog(
            title = "वर्ष चुनें",
            items = yearOptions,
            label = { it.toString() },
            onDismiss = { activePicker = VoterPicker.NONE },
            onPick = { picked ->
                activePicker = VoterPicker.NONE
                if (picked != selectedYear) {
                    selectedYear = picked
                    savedPdfs = emptyList()
                    statusMessage = null
                    selectedState?.let { loadRollTypes(it, picked, allowYearFallback = false) }
                }
            }
        )
        VoterPicker.ROLL_TYPE -> PickerDialog(
            title = "वोटर लिस्ट प्रकार चुनें",
            items = rollTypes,
            label = {
                if (it.publishDate.isNotBlank()) "${it.displayName} (${it.publishDate})"
                else it.displayName
            },
            onDismiss = { activePicker = VoterPicker.NONE },
            onPick = { picked ->
                activePicker = VoterPicker.NONE
                selectedRollType = picked
                savedPdfs = emptyList()
                statusMessage = null
                val st = selectedState
                val ac = selectedAc
                if (st != null && ac != null) {
                    loadLanguagesAndParts(st, ac, picked, selectedYear)
                }
            }
        )
        VoterPicker.LANGUAGE -> PickerDialog(
            title = "भाषा चुनें",
            items = languages,
            label = { "${it.label} (${it.code})" },
            onDismiss = { activePicker = VoterPicker.NONE },
            onPick = { picked ->
                activePicker = VoterPicker.NONE
                selectedLanguage = picked
                if (captcha == null) loadCaptcha()
            }
        )
        VoterPicker.PARTS -> MultiPartPickerDialog(
            parts = parts,
            selected = selectedPartNumbers,
            maxSelection = MAX_PARTS_PER_REQUEST,
            onDismiss = { activePicker = VoterPicker.NONE },
            onConfirm = { picked ->
                selectedPartNumbers = picked
                activePicker = VoterPicker.NONE
                if (picked.isNotEmpty() && captcha == null && selectedLanguage != null) {
                    loadCaptcha()
                }
            }
        )
    }
}

@Composable
private fun MultiPartPickerDialog(
    parts: List<VoterPart>,
    selected: Set<Int>,
    maxSelection: Int,
    onDismiss: () -> Unit,
    onConfirm: (Set<Int>) -> Unit
) {
    var query by remember { mutableStateOf("") }
    var draft by remember(selected) { mutableStateOf(selected) }
    val filtered = remember(parts, query) {
        if (query.isBlank()) parts
        else parts.filter {
            val label = "${it.partNumber} ${it.partName}"
            HindiMatcher.matches(query.trim(), label)
        }
    }

    GlassDialog(
        onDismissRequest = onDismiss,
        title = {
            Column {
                Text("भाग / मतदान केंद्र चुनें", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                Text(
                    "चुने गए: ${draft.size}/$maxSelection (अधिकतम $maxSelection)",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        buttons = {
            TextButton(onClick = { draft = emptySet() }) { Text("साफ़ करें") }
            Spacer(Modifier.weight(1f))
            TextButton(onClick = onDismiss) { Text("रद्द") }
            Button(onClick = { onConfirm(draft) }) { Text("ठीक है") }
        }
    ) {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            label = { Text("भाग संख्या या नाम खोजें...") },
            singleLine = true,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(8.dp))
        LazyColumn(Modifier.heightIn(max = 360.dp)) {
            items(filtered, key = { it.partNumber }) { part ->
                val checked = part.partNumber in draft
                val canCheckMore = draft.size < maxSelection
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .clickable {
                            draft = if (checked) {
                                draft - part.partNumber
                            } else if (canCheckMore) {
                                draft + part.partNumber
                            } else {
                                draft
                            }
                        }
                        .padding(horizontal = 4.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(
                        checked = checked,
                        enabled = checked || canCheckMore,
                        onCheckedChange = { want ->
                            draft = if (want && canCheckMore) draft + part.partNumber
                            else if (!want) draft - part.partNumber
                            else draft
                        }
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        "${part.partNumber} - ${part.partName}",
                        fontSize = 14.sp,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }
            if (filtered.isEmpty()) {
                item {
                    Text(
                        "कोई भाग नहीं मिला",
                        Modifier.padding(12.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}
