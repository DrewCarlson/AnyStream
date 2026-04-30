package anystream.db.converter

import org.jooq.Converter

/**
 * jOOQ's Kotlin code generator emits `AutoConverter<Long, Long>` for forced
 * `kotlin.Long` types using `Long::class.java`, which resolves to the **primitive**
 * `long.class`. `Convert.convert(null, long.class)` returns the primitive
 * default `0L` rather than null, silently corrupting nullable BIGINT columns.
 *
 * This converter forces the boxed `java.lang.Long` on both sides so null
 * round-trips cleanly through the binding layer.
 */
@Suppress("UNUSED")
class NullSafeLongConverter : Converter<Long, Long> {
    override fun fromType(): Class<Long> = java.lang.Long::class.java as Class<Long>

    override fun toType(): Class<Long> = java.lang.Long::class.java as Class<Long>

    override fun from(databaseObject: Long?): Long? = databaseObject

    override fun to(userObject: Long?): Long? = userObject
}
