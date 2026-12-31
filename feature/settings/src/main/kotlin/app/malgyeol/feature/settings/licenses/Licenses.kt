package app.malgyeol.feature.settings.licenses

import android.content.Context
import androidx.annotation.RawRes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.unit.dp
import app.malgyeol.core.ui.BottomSheet
import app.malgyeol.core.ui.SheetPadding
import app.malgyeol.feature.settings.R
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** 앱에 전문을 담은 라이선스. 인터넷이 없는 판에서도 볼 수 있어야 한다. */
internal enum class License(val title: String, @param:RawRes vararg val texts: Int) {
    APACHE_2_0("Apache-2.0", R.raw.license_apache_2_0),
    LLVM("Apache-2.0 WITH LLVM-exception", R.raw.license_llvm_exception, R.raw.license_apache_2_0),
    BSD_2_CLAUSE("BSD-2-Clause", R.raw.license_bsd_2_clause_cpuinfo),
    BSD_3_CLAUSE("BSD-3-Clause", R.raw.license_bsd_3_clause_protobuf),
    BSD_3_CLAUSE_RE2("BSD-3-Clause", R.raw.license_bsd_3_clause_re2),
    BOOST_1_0("BSL-1.0", R.raw.license_boost_1_0),
    CC_BY_4_0("CC-BY-4.0", R.raw.license_cc_by_4_0),
    KHRONOS("MIT-Khronos-old", R.raw.license_khronos),
    MIT("MIT", R.raw.license_mit),
    MPL_2_0("MPL-2.0", R.raw.license_mpl_2_0),
    OPENMDW_1_1("OpenMDW-1.1", R.raw.license_openmdw_1_1),
    QUALCOMM_AI_STACK("Qualcomm AI Stack License", R.raw.license_qualcomm_ai_stack, R.raw.notice_qnn_runtime),
}

/**
 * 앱에 들어 있는 남의 것 하나.
 *
 * @property source 어디서 온 어느 판인지.
 * @property copyright 라이선스 전문에 이름이 없어 따로 밝혀야 하는 저작권자.
 */
internal data class Notice(val name: String, val source: String, val license: License, val copyright: String? = null)

private const val TRANSCRIBE_CPP = "github.com/handy-computer/transcribe.cpp @ fcdf11c"
private const val ONNX_RUNTIME = "ONNX Runtime 1.30.0"

/** 네이티브 엔진에 함께 컴파일되는 것. `third_party` 의 소스와 라이선스 원문을 보고 적었다. */
internal val ENGINE_NOTICES = listOf(
    Notice("transcribe.cpp", TRANSCRIBE_CPP, License.MIT, "Copyright (c) 2026 The transcribe.cpp authors"),
    Notice(
        "ggml", "github.com/ggml-org/ggml ($TRANSCRIBE_CPP)", License.MIT,
        "Copyright (c) 2023-2026 The ggml authors\nCopyright (c) 2023 Jeffrey Quesnelle and Bowen Peng (YaRN)",
    ),
    Notice("llamafile sgemm", "github.com/mozilla-ai/llamafile ($TRANSCRIBE_CPP)", License.MIT, "Copyright 2024 Mozilla Foundation"),
    Notice("llama.cpp unicode", "github.com/ggml-org/llama.cpp ($TRANSCRIBE_CPP)", License.MIT, "Copyright (c) 2023-2026 The ggml authors"),
    Notice(
        "miniz 3.1.1", "github.com/richgel999/miniz ($TRANSCRIBE_CPP)", License.MIT,
        "Copyright 2013-2014 RAD Game Tools and Valve Software\n" +
            "Copyright 2010-2014 Rich Geldreich and Tenacious Software LLC\nAll Rights Reserved.",
    ),
    Notice(
        "Silero VAD 6.2.3", "github.com/snakers4/silero-vad ($TRANSCRIBE_CPP)", License.MIT,
        "Copyright (c) 2020-present Silero Team",
    ),
    Notice("SLEEF xlogf", "github.com/shibatch/sleef ($TRANSCRIBE_CPP)", License.BOOST_1_0, "Copyright Naoki Shibata and contributors"),
    Notice("Vulkan-Headers", "github.com/KhronosGroup/Vulkan-Headers", License.APACHE_2_0, "Copyright 2015-2026 The Khronos Group Inc."),
    Notice("SPIRV-Headers", "github.com/KhronosGroup/SPIRV-Headers", License.KHRONOS),
    Notice("LLVM libc++, libc++abi, libunwind", "Android NDK 27.1.12297006", License.LLVM),
)

/**
 * NPU 로 전사할 때 쓰는 라이브러리와 그 안에 링크된 것. ONNX Runtime 은 원격 측정을 빼고 직접 만들어, 만들 때
 * 실제로 링크한 목록을 보고 적었다.
 */
internal val NPU_NOTICES = listOf(
    Notice(ONNX_RUNTIME, "github.com/microsoft/onnxruntime @ f2c39fe", License.MIT, "Copyright (c) Microsoft Corporation"),
    Notice(
        "ONNX Runtime QNN Execution Provider 2.9.0", "github.com/onnxruntime/onnxruntime-qnn", License.MIT,
        "Copyright (c) Qualcomm Technologies, Inc. and/or its subsidiaries.\nCopyright (c) Microsoft Corporation",
    ),
    Notice("Qualcomm AI Engine Direct (QNN) 2.53.0", "com.qualcomm.qti:qnn-runtime:2.53.0", License.QUALCOMM_AI_STACK),
    Notice("Abseil 20250814.0", "github.com/abseil/abseil-cpp ($ONNX_RUNTIME)", License.APACHE_2_0),
    Notice("Arm KleidiAI 1.20.0", "github.com/ARM-software/kleidiai ($ONNX_RUNTIME)", License.APACHE_2_0),
    Notice("Boost.Mp11 1.82.0", "github.com/boostorg/mp11 ($ONNX_RUNTIME)", License.BOOST_1_0, "Copyright 2015-2017 Peter Dimov"),
    Notice("cpuinfo", "github.com/pytorch/cpuinfo @ 66ee79c ($ONNX_RUNTIME)", License.BSD_2_CLAUSE),
    Notice(
        "date 3.0.1", "github.com/HowardHinnant/date ($ONNX_RUNTIME)", License.MIT,
        "Copyright (c) 2015, 2016, 2017 Howard Hinnant\nCopyright (c) 2016 Adrian Colomitchi\nCopyright (c) 2017 Florian Dang\n" +
            "Copyright (c) 2017 Paul Thompson\nCopyright (c) 2018, 2019 Tomasz Kamiński\nCopyright (c) 2019 Jiangang Zhuang",
    ),
    // MPL 은 소스를 얻는 길을 알리게 한다. 고치지 않고 썼으므로 이 자리가 그 소스다.
    Notice("Eigen", "github.com/eigen-mirror/eigen @ 1d8b82b ($ONNX_RUNTIME)", License.MPL_2_0),
    Notice("FlatBuffers 23.5.26", "github.com/google/flatbuffers ($ONNX_RUNTIME)", License.APACHE_2_0),
    Notice("Guidelines Support Library 4.2.1", "github.com/microsoft/GSL ($ONNX_RUNTIME)", License.MIT, "Copyright (c) 2015 Microsoft Corporation"),
    Notice("JSON for Modern C++ 3.11.3", "github.com/nlohmann/json ($ONNX_RUNTIME)", License.MIT, "Copyright (c) 2013-2022 Niels Lohmann"),
    Notice("ONNX 1.22.0", "github.com/onnx/onnx ($ONNX_RUNTIME)", License.APACHE_2_0),
    Notice("Protocol Buffers 33.6", "github.com/protocolbuffers/protobuf ($ONNX_RUNTIME)", License.BSD_3_CLAUSE),
    Notice("RE2 2024-07-02", "github.com/google/re2 ($ONNX_RUNTIME)", License.BSD_3_CLAUSE_RE2),
    Notice("SafeInt 3.0.28", "github.com/dcleblanc/SafeInt ($ONNX_RUNTIME)", License.MIT, "Copyright (c) 2018 Microsoft"),
    Notice("utf8_range", "github.com/protocolbuffers/protobuf ($ONNX_RUNTIME)", License.MIT, "Copyright (c) 2019 Yibo Cai\nCopyright 2022 Google LLC"),
)

/** 화면의 그림과 벤치마크의 소리. */
internal val CONTENT_NOTICES = listOf(
    Notice("Material Symbols", "github.com/google/material-design-icons", License.APACHE_2_0),
    Notice(
        "FLEURS ko_kr", "huggingface.co/datasets/google/fleurs @ 70bb2e84b976b7e960aa89f1c648e09c59f894dd\n" +
            "test split, 앞의 세 문장을 이어 붙이고 16-bit WAV 로 바꿨다.",
        License.CC_BY_4_0, "Google, FLEURS: Few-shot Learning Evaluation of Universal Representations of Speech",
    ),
)

/** 앱을 만들 때 licensee 플러그인이 실제 의존성의 POM 에서 뽑아 넣은 목록. */
internal fun Context.libraryNotices(): List<Notice> =
    LENIENT.decodeFromString<List<Artifact>>(assets.open(ARTIFACTS).use { it.readBytes().decodeToString() })
        .map(Artifact::toNotice)

private const val ARTIFACTS = "app/cash/licensee/artifacts.json"
private val LENIENT = Json { ignoreUnknownKeys = true }

@Serializable
private data class Artifact(val groupId: String, val artifactId: String, val version: String, val spdxLicenses: List<Spdx>) {
    fun toNotice() = Notice(
        artifactId, "$groupId:$artifactId:$version",
        // 앱의 build.gradle.kts 가 허용한 라이선스뿐이다. 새 라이선스를 허용하면 여기에 전문도 넣어야 한다.
        spdxLicenses.first().let { spdx -> License.entries.first { it.title == spdx.identifier } },
    )
}

@Serializable
private data class Spdx(val identifier: String)

/** 이름, 출처, 저작권자, 라이선스 전문. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LicenseSheet(title: String, source: String, license: License, copyright: String?, onDismiss: () -> Unit) {
    BottomSheet(title, onDismiss) {
        SelectionContainer {
            Column(Modifier.padding(horizontal = SheetPadding)) {
                Text(source, Modifier.padding(bottom = 16.dp), style = MaterialTheme.typography.bodyMedium)
                val original = MaterialTheme.typography.bodySmall.copy(localeList = LocaleList("en"))
                Text(license.title, style = original)
                if (copyright != null) Text(copyright, Modifier.padding(top = 12.dp), style = original)
                license.texts.flatMap { licenseText(it) }.forEach { Text(it, Modifier.padding(top = 12.dp), style = original) }
            }
        }
    }
}

/**
 * 원문은 80칸에서 줄을 바꾼다. 좁은 화면에서 들쭉날쭉하지 않게 문단으로 잇는다.
 *
 * QNN 의 고지는 13만 자다. 글 하나로 그리면 글자를 키웠을 때 Compose 가 잴 수 있는 높이(26만 픽셀)를 넘어 끝이
 * 잘리므로 토막으로 나눈다.
 */
@Composable
private fun licenseText(@RawRes license: Int): List<String> {
    val resources = LocalResources.current
    return remember(license) {
        resources.openRawResource(license).use { it.readBytes().decodeToString() }
            .trim().split(Regex("""\n\s*\n""")).map { it.trim().replace(Regex("""\s*\n\s*"""), " ") }
            .chunked(PARAGRAPHS_IN_TEXT) { it.joinToString("\n\n") }
    }
}

private const val PARAGRAPHS_IN_TEXT = 20
