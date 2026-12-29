package app.malgyeol.feature.settings.licenses

import android.content.Context
import androidx.annotation.RawRes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.unit.dp
import app.malgyeol.feature.settings.R
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** 앱에 전문을 담은 라이선스. 인터넷이 없는 판에서도 볼 수 있어야 한다. */
internal enum class License(val title: String, @param:RawRes vararg val texts: Int) {
    APACHE_2_0("Apache-2.0", R.raw.license_apache_2_0),
    LLVM("Apache-2.0 WITH LLVM-exception", R.raw.license_llvm_exception, R.raw.license_apache_2_0),
    BSD_3_CLAUSE("BSD-3-Clause", R.raw.license_bsd_3_clause_protobuf),
    BOOST_1_0("BSL-1.0", R.raw.license_boost_1_0),
    CC_BY_4_0("CC-BY-4.0", R.raw.license_cc_by_4_0),
    KHRONOS("MIT-Khronos-old", R.raw.license_khronos),
    MIT("MIT", R.raw.license_mit),
    OPENMDW_1_1("OpenMDW-1.1", R.raw.license_openmdw_1_1),
}

/**
 * 앱에 들어 있는 남의 것 하나.
 *
 * @property source 어디서 온 어느 판인지.
 * @property copyright 라이선스 전문에 이름이 없어 따로 밝혀야 하는 저작권자.
 */
internal data class Notice(val name: String, val source: String, val license: License, val copyright: String? = null)

private const val TRANSCRIBE_CPP = "github.com/handy-computer/transcribe.cpp @ fcdf11c"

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
    ModalBottomSheet(onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        SelectionContainer {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 32.dp)) {
                Text(title, style = MaterialTheme.typography.titleLarge)
                Text(source, Modifier.padding(vertical = 16.dp), style = MaterialTheme.typography.bodyMedium)
                val original = MaterialTheme.typography.bodySmall.copy(localeList = LocaleList("en"))
                Text(license.title, style = original)
                if (copyright != null) Text(copyright, Modifier.padding(top = 12.dp), style = original)
                license.texts.forEach { Text(licenseText(it), Modifier.padding(top = 12.dp), style = original) }
            }
        }
    }
}

/** 원문은 80칸에서 줄을 바꾼다. 좁은 화면에서 들쭉날쭉하지 않게 문단으로 잇는다. */
@Composable
private fun licenseText(@RawRes license: Int): String {
    val resources = LocalResources.current
    return remember(license) {
        resources.openRawResource(license).use { it.readBytes().decodeToString() }
            .trim().split(Regex("""\n\s*\n""")).joinToString("\n\n") { it.trim().replace(Regex("""\s*\n\s*"""), " ") }
    }
}
