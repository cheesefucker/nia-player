package cheese.nia.player.player

import android.content.Context
import android.util.Log
import kotlinx.serialization.Serializable
import cheese.nia.player.data.api.Api
import java.io.File

@Serializable
data class PlayerSnapshot(
    val items: List<PlayItem>,
    val index: Int,
    val positionMs: Long,
    val repeat: RepeatMode = RepeatMode.OFF,
    val unshuffled: List<PlayItem>? = null,
)

class PlayerStore(context: Context) {
    private val file = File(context.filesDir, "player.json")
    private val lock = Any()

    fun read(): PlayerSnapshot? {
        synchronized(lock) {
            if (!file.exists()) {
                return null
            }
            return try {
                Api.json.decodeFromString(PlayerSnapshot.serializer(), file.readText())
            } catch (e: Exception) {
                Log.w("PlayerStore", "Не удалось прочитать очередь", e)
                null
            }
        }
    }

    fun write(snapshot: PlayerSnapshot) {
        synchronized(lock) {
            try {
                val temp = File(file.parentFile, file.name + ".tmp")
                temp.writeText(Api.json.encodeToString(PlayerSnapshot.serializer(), snapshot))
                temp.renameTo(file)
            } catch (e: Exception) {
                Log.w("PlayerStore", "Не удалось сохранить очередь", e)
            }
        }
    }
}
