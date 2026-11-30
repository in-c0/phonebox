import ambient.*
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

class DiskStore(private val file: File): SessionStore {
    var fail = false
    override fun load() = if (file.exists()) file.readBytes() else null
    override fun save(snapshot: ByteArray) {
        if (fail) error("injected write failure")
        val temp = File(file.parentFile, "snapshot.tmp")
        temp.outputStream().use { it.write(snapshot); it.fd.sync() }
        Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }
}
fun main() {
    val dir = Files.createTempDirectory("ambient-test").toFile()
    try {
        val store = DiskStore(File(dir,"sessions"))
        var b = SessionBook(store)
        check(b.wake("GPT",true)); check(b.append("GPT","한국어 😀"))
        check(b.wake("Claude",true)); check(b.append("Claude","second"))
        val c = b.authorize("Claude",true,true,false)!!
        b = SessionBook(store)
        check(b.draft("GPT")=="한국어 😀"); check(b.unresolved()==listOf(c))
        check(!b.append("GPT","unauthorized")); check(b.authorize("Claude",true,true,false)==null)
        check(b.wake("Claude",true)); check(b.authorize("Claude",true,true,false)==null)
        check(!b.cancel("Claude")); check(!b.acknowledge("Claude","wrong"))
        check(b.acknowledge("Claude",c.id)); b=SessionBook(store)
        check(b.unresolved().isEmpty()); check(b.draft("Claude")=="")
        check(b.wake("GPT",true)); store.fail=true
        check(runCatching { b.authorize("GPT",true,true,false) }.isFailure)
        check(!b.wake("GPT",true)); check(b.unresolved().isEmpty())
        store.fail=false; b=SessionBook(store); check(b.draft("GPT")=="한국어 😀")
        check(b.wake("GPT",true)); check(b.cancel("GPT")); check(SessionBook(store).draft("GPT")=="")
        File(dir,"sessions").writeBytes(byteArrayOf(1,2)); check(runCatching { SessionBook(store) }.isFailure)
        println("Recovery checks passed")
    } finally { dir.deleteRecursively() }
}
