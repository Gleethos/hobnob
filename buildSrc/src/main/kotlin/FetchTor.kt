import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations
import java.io.File
import java.net.URI
import java.security.MessageDigest
import javax.inject.Inject

/** Downloads one of the Tor Project's bundles, checks that it is the pinned one, and unpacks it. */
abstract class FetchTor @Inject constructor(private val processes: ExecOperations) : DefaultTask() {

    @get:Input abstract val url: Property<String>
    @get:Input abstract val sha256: Property<String>
    @get:OutputDirectory abstract val directory: DirectoryProperty

    @TaskAction fun fetch() {
        val target = directory.get().asFile
        val archive = File(target, "bundle.tar.gz")
        if (!archive.isFile || digestOf(archive) != sha256.get()) {
            URI(url.get()).toURL().openStream().use { input -> archive.outputStream().use { input.copyTo(it) } }
            val digest = digestOf(archive)
            if (digest != sha256.get()) {
                archive.delete()
                throw GradleException("Wrong SHA-256 for ${url.get()}: $digest")
            }
        }
        processes.exec { commandLine("tar", "-xzf", archive.path, "-C", target.path, "tor", "data") }
    }

    private fun digestOf(file: File): String =
        MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }
}
