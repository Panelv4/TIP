package dev.tip.core.apps

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

class InMemorySpatialAppStore : SpatialAppStore {
    private val apps = linkedMapOf<String, PersistedSpatialApp>()

    @Synchronized
    override fun loadAll(): List<PersistedSpatialApp> = apps.values.map(::copyPersistedApp)

    @Synchronized
    override fun save(app: PersistedSpatialApp) {
        apps[app.instanceId] = sanitizeForPersistence(copyPersistedApp(app))
    }

    @Synchronized
    override fun delete(instanceId: String) {
        apps.remove(instanceId)
    }
}

class InMemorySpatialAppAuditStore : SpatialAppAuditStore {
    private val entries = mutableListOf<SpatialAppAuditEntry>()

    @Synchronized
    override fun loadRecent(limit: Int): List<SpatialAppAuditEntry> = entries.takeLast(limit.coerceAtLeast(0))

    @Synchronized
    override fun append(entry: SpatialAppAuditEntry) {
        entries += entry.copy(detail = entry.detail.take(160))
        if (entries.size > MAX_AUDIT_ENTRIES) entries.removeAt(0)
    }
}

/** Versioned, bounded app-state file. The Android host should place it in internal app storage. */
class FileSpatialAppStore(private val file: File) : SpatialAppStore {
    @Synchronized
    override fun loadAll(): List<PersistedSpatialApp> {
        if (!file.exists()) return emptyList()
        if (file.length() > MAX_FILE_BYTES) throw IOException("Spatial app store exceeds its size limit")
        DataInputStream(BufferedInputStream(FileInputStream(file))).use { input ->
            if (input.readInt() != APP_MAGIC || input.readInt() != FILE_VERSION) throw IOException("Unsupported spatial app store")
            val count = input.readInt()
            if (count !in 0..MAX_APPS) throw IOException("Invalid spatial app count")
            val apps = List(count) { readPersistedApp(input) }
            if (input.read() != -1) throw IOException("Trailing data in spatial app store")
            return apps
        }
    }

    @Synchronized
    override fun save(app: PersistedSpatialApp) {
        val safeApp = sanitizeForPersistence(copyPersistedApp(app))
        val apps = loadAll().associateBy { it.instanceId }.toMutableMap()
        apps[safeApp.instanceId] = safeApp
        if (apps.size > MAX_APPS) throw IOException("Spatial app store is full")
        writeAtomically(file, MAX_FILE_BYTES) { output ->
            output.writeInt(APP_MAGIC)
            output.writeInt(FILE_VERSION)
            output.writeInt(apps.size)
            apps.values.forEach { writePersistedApp(output, it) }
        }
    }

    @Synchronized
    override fun delete(instanceId: String) {
        if (!file.exists()) return
        val apps = loadAll().filterNot { it.instanceId == instanceId }
        writeAtomically(file, MAX_FILE_BYTES) { output ->
            output.writeInt(APP_MAGIC)
            output.writeInt(FILE_VERSION)
            output.writeInt(apps.size)
            apps.forEach { writePersistedApp(output, it) }
        }
    }
}

/** Bounded append-only audit history, rewritten atomically to avoid partial records. */
class FileSpatialAppAuditStore(private val file: File) : SpatialAppAuditStore {
    @Synchronized
    override fun loadRecent(limit: Int): List<SpatialAppAuditEntry> {
        if (limit <= 0 || !file.exists()) return emptyList()
        if (file.length() > MAX_AUDIT_FILE_BYTES) throw IOException("Spatial app audit log exceeds its size limit")
        DataInputStream(BufferedInputStream(FileInputStream(file))).use { input ->
            if (input.readInt() != AUDIT_MAGIC || input.readInt() != FILE_VERSION) throw IOException("Unsupported spatial app audit log")
            val count = input.readInt()
            if (count !in 0..MAX_AUDIT_ENTRIES) throw IOException("Invalid audit entry count")
            val entries = List(count) { readAuditEntry(input) }
            if (input.read() != -1) throw IOException("Trailing data in spatial app audit log")
            return entries.takeLast(limit)
        }
    }

    @Synchronized
    override fun append(entry: SpatialAppAuditEntry) {
        val entries = loadRecent(MAX_AUDIT_ENTRIES).toMutableList()
        entries += entry.copy(detail = entry.detail.take(160))
        val bounded = entries.takeLast(MAX_AUDIT_ENTRIES)
        writeAtomically(file, MAX_AUDIT_FILE_BYTES) { output ->
            output.writeInt(AUDIT_MAGIC)
            output.writeInt(FILE_VERSION)
            output.writeInt(bounded.size)
            bounded.forEach { writeAuditEntry(output, it) }
        }
    }
}

private fun sanitizeForPersistence(app: PersistedSpatialApp): PersistedSpatialApp {
    val secureKeys = app.spec.components.filter { it.secure }.mapNotNull { it.stateKey }.toSet()
    return app.copy(
        spec = app.spec.copy(
            initialState = app.spec.initialState.mapValues { (key, value) -> if (key in secureKeys) "" else value },
            components = app.spec.components.map { it.copy(acceptedInputs = it.acceptedInputs.toSet()) },
            requiredCapabilities = app.spec.requiredCapabilities.toSet(),
        ),
        state = app.state.mapValues { (key, value) -> if (key in secureKeys) "" else value },
    )
}

private fun copyPersistedApp(app: PersistedSpatialApp): PersistedSpatialApp = app.copy(
    spec = app.spec.copy(
        requiredCapabilities = app.spec.requiredCapabilities.toSet(),
        initialState = app.spec.initialState.toMap(),
        components = app.spec.components.map { it.copy(acceptedInputs = it.acceptedInputs.toSet()) },
    ),
    state = app.state.toMap(),
)

private fun writePersistedApp(output: DataOutputStream, app: PersistedSpatialApp) {
    output.writeBoundedString(app.instanceId, 128)
    val spec = app.spec
    output.writeInt(spec.specVersion)
    output.writeBoundedString(spec.appId, 64)
    output.writeBoundedString(spec.name, 80)
    output.writeDouble(spec.surfaceWidthUnits)
    output.writeDouble(spec.surfaceHeightUnits)
    output.writeInt(spec.requiredCapabilities.size)
    spec.requiredCapabilities.sortedBy { it.ordinal }.forEach { output.writeInt(it.ordinal) }
    output.writeStringMap(spec.initialState)
    output.writeInt(spec.components.size)
    spec.components.forEach { component ->
        output.writeBoundedString(component.id, 64)
        output.writeInt(component.type.ordinal)
        output.writeDouble(component.bounds.x)
        output.writeDouble(component.bounds.y)
        output.writeDouble(component.bounds.width)
        output.writeDouble(component.bounds.height)
        output.writeBoundedString(component.label, 256)
        output.writeBoolean(component.stateKey != null)
        component.stateKey?.let { output.writeBoundedString(it, 64) }
        output.writeBoolean(component.secure)
        output.writeInt(component.acceptedInputs.size)
        component.acceptedInputs.sortedBy { it.ordinal }.forEach { output.writeInt(it.ordinal) }
        writeAction(output, component.action)
    }
    output.writeStringMap(app.state)
}

private fun readPersistedApp(input: DataInputStream): PersistedSpatialApp {
    val instanceId = input.readBoundedString(128)
    val version = input.readInt()
    val appId = input.readBoundedString(64)
    val name = input.readBoundedString(80)
    val width = input.readDouble()
    val height = input.readDouble()
    val capabilities = List(input.readBoundedCount(SpatialCapability.values().size)) {
        enumValue<SpatialCapability>(input.readInt())
    }.toSet()
    val initialState = input.readStringMap(MAX_STATE_ITEMS)
    val components = List(input.readBoundedCount(MAX_COMPONENTS)) {
        val id = input.readBoundedString(64)
        val type = enumValue<SpatialUiComponentType>(input.readInt())
        val bounds = SpatialUiBounds(
            input.readDouble(), input.readDouble(), input.readDouble(), input.readDouble(),
        )
        val label = input.readBoundedString(256)
        val stateKey = if (input.readBoolean()) input.readBoundedString(64) else null
        val secure = input.readBoolean()
        val acceptedInputs = List(input.readBoundedCount(SpatialInputSource.values().size)) {
            enumValue<SpatialInputSource>(input.readInt())
        }.toSet()
        val action = readAction(input)
        SpatialUiComponent(id, type, bounds, label, stateKey, action, acceptedInputs, secure)
    }
    val state = input.readStringMap(MAX_STATE_ITEMS)
    val spec = SpatialAppSpec(version, appId, name, width, height, capabilities, initialState, components)
    return PersistedSpatialApp(instanceId, spec, state)
}

private fun writeAction(output: DataOutputStream, action: SpatialAppAction?) {
    when (action) {
        null -> output.writeByte(0)
        is SpatialAppAction.SetText -> {
            output.writeByte(1); output.writeBoundedString(action.stateKey, 64); output.writeBoundedString(action.value, 4096)
        }
        is SpatialAppAction.AppendText -> {
            output.writeByte(2); output.writeBoundedString(action.stateKey, 64); output.writeBoundedString(action.value, 256)
        }
        is SpatialAppAction.ClearText -> {
            output.writeByte(3); output.writeBoundedString(action.stateKey, 64)
        }
        is SpatialAppAction.DeleteLastCharacter -> {
            output.writeByte(4); output.writeBoundedString(action.stateKey, 64)
        }
        is SpatialAppAction.EvaluateArithmetic -> {
            output.writeByte(5)
            output.writeBoundedString(action.expressionKey, 64)
            output.writeBoundedString(action.resultKey, 64)
            output.writeBoundedString(action.errorKey, 64)
        }
    }
}

private fun readAction(input: DataInputStream): SpatialAppAction? = when (val tag = input.readUnsignedByte()) {
    0 -> null
    1 -> SpatialAppAction.SetText(input.readBoundedString(64), input.readBoundedString(4096))
    2 -> SpatialAppAction.AppendText(input.readBoundedString(64), input.readBoundedString(256))
    3 -> SpatialAppAction.ClearText(input.readBoundedString(64))
    4 -> SpatialAppAction.DeleteLastCharacter(input.readBoundedString(64))
    5 -> SpatialAppAction.EvaluateArithmetic(
        input.readBoundedString(64), input.readBoundedString(64), input.readBoundedString(64),
    )
    else -> throw IOException("Invalid spatial action tag $tag")
}

private fun writeAuditEntry(output: DataOutputStream, entry: SpatialAppAuditEntry) {
    output.writeLong(entry.sequence)
    output.writeLong(entry.timestampMs)
    output.writeBoundedString(entry.instanceId, 128)
    output.writeBoundedString(entry.event, 64)
    output.writeBoolean(entry.componentId != null)
    entry.componentId?.let { output.writeBoundedString(it, 64) }
    output.writeInt(entry.capability?.ordinal ?: -1)
    output.writeInt(entry.decision.ordinal)
    output.writeBoundedString(entry.detail, 160)
}

private fun readAuditEntry(input: DataInputStream): SpatialAppAuditEntry {
    val sequence = input.readLong()
    val timestamp = input.readLong()
    val instanceId = input.readBoundedString(128)
    val event = input.readBoundedString(64)
    val componentId = if (input.readBoolean()) input.readBoundedString(64) else null
    val capabilityOrdinal = input.readInt()
    val capability = if (capabilityOrdinal == -1) null else enumValue<SpatialCapability>(capabilityOrdinal)
    val decision = enumValue<SpatialAppDecision>(input.readInt())
    val detail = input.readBoundedString(160)
    if (sequence <= 0L || timestamp < 0L) throw IOException("Invalid audit metadata")
    return SpatialAppAuditEntry(sequence, timestamp, instanceId, event, componentId, capability, decision, detail)
}

private fun DataOutputStream.writeStringMap(values: Map<String, String>) {
    if (values.size > MAX_STATE_ITEMS) throw IOException("Too many spatial app state entries")
    writeInt(values.size)
    values.toSortedMap().forEach { (key, value) ->
        writeBoundedString(key, 64)
        writeBoundedString(value, 4096)
    }
}

private fun DataInputStream.readStringMap(maxCount: Int): Map<String, String> {
    val count = readBoundedCount(maxCount)
    val values = linkedMapOf<String, String>()
    repeat(count) {
        val key = readBoundedString(64)
        val value = readBoundedString(4096)
        if (values.put(key, value) != null) throw IOException("Duplicate spatial app state key")
    }
    return values
}

private fun DataOutputStream.writeBoundedString(value: String, maxChars: Int) {
    if (value.length > maxChars) throw IOException("Spatial app string exceeds its size limit")
    writeUTF(value)
}

private fun DataInputStream.readBoundedString(maxChars: Int): String {
    val value = readUTF()
    if (value.length > maxChars) throw IOException("Spatial app string exceeds its size limit")
    return value
}

private fun DataInputStream.readBoundedCount(maxCount: Int): Int {
    val count = readInt()
    if (count !in 0..maxCount) throw IOException("Invalid spatial app collection size")
    return count
}

private inline fun <reified T : Enum<T>> enumValue(index: Int): T =
    enumValues<T>().getOrNull(index) ?: throw IOException("Invalid enum value")

private fun writeAtomically(file: File, maxBytes: Long, writer: (DataOutputStream) -> Unit) {
    val parent = file.absoluteFile.parentFile ?: throw IOException("Spatial app store has no parent directory")
    if (!parent.exists() && !parent.mkdirs()) throw IOException("Could not create spatial app store directory")
    val temporary = File(parent, "${file.name}.tmp")
    try {
        FileOutputStream(temporary).use { fileOutput ->
            val output = DataOutputStream(BufferedOutputStream(fileOutput))
            writer(output)
            output.flush()
            fileOutput.fd.sync()
        }
        if (temporary.length() > maxBytes) throw IOException("Spatial app data exceeds its size limit")
        try {
            Files.move(
                temporary.toPath(), file.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    } finally {
        if (temporary.exists()) temporary.delete()
    }
}

private const val APP_MAGIC = 0x54495041 // "TIPA"
private const val AUDIT_MAGIC = 0x5449504C // "TIPL"
private const val FILE_VERSION = 1
private const val MAX_APPS = 16
private const val MAX_COMPONENTS = 64
private const val MAX_STATE_ITEMS = 64
private const val MAX_AUDIT_ENTRIES = 512
private const val MAX_FILE_BYTES = 16L * 1024L * 1024L
private const val MAX_AUDIT_FILE_BYTES = 1L * 1024L * 1024L
