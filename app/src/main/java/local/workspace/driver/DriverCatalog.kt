package local.workspace.driver

import local.workspace.model.Distribution
import local.workspace.model.GuestArchitecture
import org.json.JSONObject

internal enum class MesaGpu(val label: String, val library: String, val manifest: String, val deviceNode: String) {
    PanVk("Mali · PanVK", "libvulkan_panfrost.so", "panfrost_icd.aarch64.json", "/dev/mali0"),
    Turnip("Adreno · Turnip", "libvulkan_freedreno.so", "freedreno_icd.aarch64.json", "/dev/kgsl-3d0");

    fun isManifestPath(path: String) = path.startsWith("usr/share/vulkan/icd.d/" + manifest.substringBefore('.')) &&
        path.substringAfter("usr/share/vulkan/icd.d/").let { '/' !in it && it.endsWith(".json") }
}

internal enum class MesaSource(
    val id: String, val label: String, val repo: String, val families: Set<MesaGpu>, val distributionSpecific: Boolean = false,
    val offersLinux: Boolean = true,
) {
    LFDev("lfdev", "LFDev", "lfdevs/mesa-for-android-container", MesaGpu.entries.toSet(), true),
    ZenithBlue("zenithblue", "ZenithBlue", "zenithblue-oss/panvk-kbase-android", setOf(MesaGpu.PanVk)),
    JimVulkan("jimvulkan", "JimVulkan", "JimVulkan/mali-panvk", setOf(MesaGpu.PanVk), offersLinux = false),
    Nihui("nihui", "nihui", "nihui/mesa-turnip-android-driver", setOf(MesaGpu.Turnip), offersLinux = false),
    Banners("banners", "Banners", "The412Banner/Banners-Turnip", setOf(MesaGpu.Turnip));

    fun parse(release: UpstreamDriverRelease): List<MesaRelease> = parsers.getValue(this).parse(release)

    companion object {
        fun identify(id: String) = entries.firstOrNull { it.id == id }
    }
}

internal enum class DriverFormat { DistributionTar, Library, Zip }
internal data class DriverAsset(val name: String, val digest: String, val bytes: Long, val url: String)
internal data class UpstreamDriverRelease(val tag: String, val notes: String, val assets: List<DriverAsset>)

internal data class DriverMatch(
    val variant: String = "",
    val adrenoModels: Set<Int> = emptySet(),
    val adrenoSeries: Set<Int> = emptySet(),
    val minGlibc: String = "",
    val oneUi: Boolean = false,
) {
    fun accepts(device: DriverDevice) = (!oneUi || device.samsung) &&
        (device.adreno == null || (adrenoModels.isEmpty() && adrenoSeries.isEmpty()) ||
            device.adreno in adrenoModels || device.adreno / 100 in adrenoSeries)

    fun encode() = JSONObject().put("variant", variant).put("models", adrenoModels.joinToString(","))
        .put("series", adrenoSeries.joinToString(",")).put("minGlibc", minGlibc).put("oneUi", oneUi)

    companion object {
        fun decode(record: JSONObject?) = DriverMatch(record?.optString("variant").orEmpty(),
            numbers(record?.optString("models")), numbers(record?.optString("series")),
            record?.optString("minGlibc").orEmpty(), record?.optBoolean("oneUi") == true)

        private fun numbers(text: String?) = text.orEmpty().split(',').mapNotNull(String::toIntOrNull).toSet()
    }
}

internal data class MesaRelease(
    val tag: String, val file: DriverAsset, val target: String, val gpu: MesaGpu, val source: MesaSource,
    val format: DriverFormat, val manifest: DriverAsset? = null, val match: DriverMatch = DriverMatch(),
    val architecture: GuestArchitecture = GuestArchitecture.ARM64,
) {
    val digest get() = file.digest
    val bytes get() = file.bytes
    val title get() = if (match.variant.isEmpty()) tag else "$tag · ${match.variant}"
    fun accepts(device: DriverDevice) = device.accepts(gpu, architecture) && match.accepts(device)
    fun supports(guest: Distribution?) = supportsLinuxDriver(target, architecture, guest)
}

private fun interface DriverSourceParser {
    fun parse(release: UpstreamDriverRelease): List<MesaRelease>
}

private val parsers: Map<MesaSource, DriverSourceParser> = mapOf(
    MesaSource.LFDev to LFDevParser, MesaSource.ZenithBlue to ZenithBlueParser,
    MesaSource.JimVulkan to JimVulkanParser, MesaSource.Nihui to NihuiParser, MesaSource.Banners to BannersParser,
)

private object LFDevParser : DriverSourceParser {
    private enum class Series(val prefix: String, val asset: String, val gpu: MesaGpu) {
        PanVk("panvk", "panvk", MesaGpu.PanVk),
        Turnip("turnip", "turnip", MesaGpu.Turnip),
        Mesa("mesa", "mesa-for-android-container", MesaGpu.Turnip),
    }

    override fun parse(release: UpstreamDriverRelease): List<MesaRelease> {
        val series = Series.entries.firstOrNull { release.tag.startsWith("${it.prefix}-") } ?: return emptyList()
        val version = release.tag.removePrefix("${series.prefix}-")
        val prefix = "${series.asset}_${version}_"
        val architectureSuffix = Regex("_(arm64|aarch64|armhf|armv7|x86_64|i686)\\.tar(?:\\.gz)?$")
        return release.assets.mapNotNull { file ->
            if (series == Series.Turnip && file.name.startsWith("vulkan-freedreno-") &&
                file.name.endsWith("-aarch64.pkg.tar.xz"))
                return@mapNotNull MesaRelease(release.tag, file, "archlinux", series.gpu, MesaSource.LFDev,
                    DriverFormat.DistributionTar)
            val suffix = architectureSuffix.find(file.name) ?: return@mapNotNull null
            if (!file.name.startsWith(prefix) || suffix.range.first < prefix.length) return@mapNotNull null
            val target = file.name.substring(prefix.length, suffix.range.first)
            // Nix archives contain store paths, which cannot be relocated into the guest's session directory.
            if (!MesaDepot.validTarget(target) || target == "nixos") return@mapNotNull null
            val architecture = when (suffix.groupValues[1]) {
                "arm64", "aarch64" -> GuestArchitecture.ARM64
                "armhf", "armv7" -> GuestArchitecture.ARM
                "x86_64" -> GuestArchitecture.X86_64
                "i686" -> GuestArchitecture.X86
                else -> return@mapNotNull null
            }
            MesaRelease(release.tag, file, target, series.gpu, MesaSource.LFDev,
                DriverFormat.DistributionTar, architecture = architecture)
        }
    }
}

private object ZenithBlueParser : DriverSourceParser {
    override fun parse(release: UpstreamDriverRelease) = buildList {
        val gpu = MesaGpu.PanVk
        val manifest = release.assets.firstOrNull { it.name == gpu.manifest }
        for (file in release.assets) {
            val target = when (file.name) {
                "libvulkan_panfrost-glibc-aarch64.so" -> if (manifest != null) MesaInstall.glibcTarget else continue
                "libvulkan_panfrost-android-aarch64.so" -> MesaInstall.androidTarget
                else -> continue
            }
            add(MesaRelease(release.tag, file, target, gpu, MesaSource.ZenithBlue,
                DriverFormat.Library, manifest.takeIf { target == MesaInstall.glibcTarget },
                match = DriverMatch(minGlibc = if (target == MesaInstall.glibcTarget) "2.38" else "")))
        }
    }
}

private object NihuiParser : DriverSourceParser {
    override fun parse(release: UpstreamDriverRelease) = release.assets
        .filter { it.name == "mesa-turnip-android-${release.tag}.zip" }
        .map { MesaRelease(release.tag, it, MesaInstall.androidTarget, MesaGpu.Turnip, MesaSource.Nihui, DriverFormat.Zip) }
}

private object JimVulkanParser : DriverSourceParser {
    private val archive = Regex("mali-panvk-[0-9]+\\.[0-9]+\\.[0-9]+(?:-devel)?-r[0-9]+\\.zip")

    override fun parse(release: UpstreamDriverRelease) = release.assets
        .filter { archive.matches(it.name) }
        .map { MesaRelease(release.tag, it, MesaInstall.androidTarget, MesaGpu.PanVk, MesaSource.JimVulkan, DriverFormat.Zip) }
}

private object BannersParser : DriverSourceParser {
    private val code = Regex("`(Turnip-[A-Za-z0-9._-]+\\.zip)`")
    private val series = Regex("\\b([6-9])xx\\b", RegexOption.IGNORE_CASE)
    private val model = Regex("\\b([6-9][0-9]{2})\\b")
    private val glibc = Regex("glibc\\s+(\\d+\\.\\d+)", RegexOption.IGNORE_CASE)

    override fun parse(release: UpstreamDriverRelease): List<MesaRelease> {
        val matches = buildMap {
            for (line in release.notes.lineSequence()) {
                val cells = line.trim().trim('|').split('|').map(String::trim)
                if (cells.size < 3 || !cells[0].startsWith("**")) continue
                val variant = cells[0].removePrefix("**").substringBefore("**").take(65)
                val restrictions = DriverMatch(variant,
                    models(cells[1]), series.findAll(cells[1]).map { it.groupValues[1].toInt() }.toSet(),
                    oneUi = variant.contains("One UI", ignoreCase = true))
                for (cell in cells.drop(2)) for (filename in code.findAll(cell)) put(filename.groupValues[1], restrictions)
            }
        }
        val prefix = "Turnip-${release.tag}"
        val minimum = glibc.find(release.notes)?.groupValues?.get(1).orEmpty()
        return release.assets.mapNotNull { file ->
            if (!file.name.endsWith(".zip") || !file.name.startsWith(prefix)) return@mapNotNull null
            val extra = file.name.removePrefix(prefix).removeSuffix(".zip")
            if (extra.isNotEmpty() && !extra.startsWith("-")) return@mapNotNull null
            val target = when {
                extra.endsWith("-Linux") -> MesaInstall.glibcTarget
                extra.endsWith("-Wayland") -> MesaInstall.bannerlatorTarget
                else -> MesaInstall.androidTarget
            }
            val key = extra.removeSuffix("-Linux").removeSuffix("-Wayland").removePrefix("-")
            val match = matches[file.name] ?: historicalMatch(key)
            MesaRelease(release.tag, file, target, MesaGpu.Turnip, MesaSource.Banners, DriverFormat.Zip,
                match = match.copy(minGlibc = if (target == MesaInstall.glibcTarget) minimum.ifEmpty { "2.38" } else ""))
        }
    }

    private fun models(text: String) = model.findAll(text).map { it.value.toInt() }.toSet()

    private fun historicalMatch(key: String) = when (key) {
        "" -> DriverMatch("Standard", adrenoSeries = setOf(6, 7))
        "A8xx" -> DriverMatch("A8xx", adrenoModels = setOf(810, 812, 825, 829, 830, 840))
        "710-720-Test" -> DriverMatch("A710/A720/A722", adrenoModels = setOf(710, 720, 722))
        "8G2-OneUI" -> DriverMatch("8 Gen 2 One UI", adrenoModels = setOf(740), oneUi = true)
        "Banners-AIO" -> DriverMatch(key, adrenoSeries = setOf(6, 7, 8))
        else -> DriverMatch(key)
    }
}
