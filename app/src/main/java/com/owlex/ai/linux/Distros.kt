package com.owlex.ai.linux

/**
 * A Linux distribution that can be installed: an official container image from Docker
 * Hub (the arm64 variant), unpacked and run with proot, as proot-distro does.
 */
data class Distro(
    val id: String,
    val name: String,
    val description: String,
    /** Docker Hub repository, e.g. "library/ubuntu". */
    val image: String,
    val tag: String,
    /** Rough download size, for the list. */
    val approxMb: Int,
    /** The package manager's install command, shown as a hint. */
    val installHint: String
)

/** Only Ubuntu: one Linux, kept working well, instead of seven that each broke differently. */
object Distros {
    val ubuntu = Distro(
        "ubuntu", "Ubuntu 24.04 LTS",
        "The most popular Linux, with apt. Node.js, Python and uv come with it for connectors.",
        "library/ubuntu", "24.04", 29, "apt install python3-flask"
    )
    val all = listOf(ubuntu)

    fun byId(id: String?): Distro? = all.firstOrNull { it.id == id }
}
