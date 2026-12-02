package local.workspace.driver

import android.os.Build
import androidx.annotation.Keep
import local.workspace.model.GuestArchitecture
import java.io.File

internal data class DriverDevice(
    val architecture: GuestArchitecture,
    val name: String = "",
    val family: MesaGpu? = null,
    val knownFamily: Boolean = false,
    val adreno: Int? = null,
    val samsung: Boolean = false,
) {
    fun accepts(gpu: MesaGpu, architecture: GuestArchitecture) = this.architecture == architecture &&
        (!knownFamily || family == gpu)

    companion object {
        val detect: DriverDevice by lazy {
            val name = runCatching { DriverGpuProbe().renderer() }.getOrNull().orEmpty()
            val family = when {
                "adreno" in name.lowercase() || File(MesaGpu.Turnip.deviceNode).exists() -> MesaGpu.Turnip
                "mali" in name.lowercase() || "immortalis" in name.lowercase() ||
                    File(MesaGpu.PanVk.deviceNode).exists() -> MesaGpu.PanVk
                Build.SOC_MANUFACTURER.equals("qualcomm", ignoreCase = true) -> MesaGpu.Turnip
                else -> null
            }
            val model = Regex("Adreno[^0-9\\n]*([0-9]{3})\\b", RegexOption.IGNORE_CASE)
                .find(name)?.groupValues?.get(1)?.toIntOrNull()
            DriverDevice(GuestArchitecture.host, name, family, name.isNotEmpty() || family != null,
                model, Build.MANUFACTURER.equals("samsung", ignoreCase = true))
        }
    }
}

@Keep
private class DriverGpuProbe {
    init { System.loadLibrary("workspace_display") }
    external fun renderer(): String?
}
