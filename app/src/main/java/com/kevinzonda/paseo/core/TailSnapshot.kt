package com.kevinzonda.paseo.core

/**
 * Both parts must be immutable once published. Successive snapshots share the fixed prefix
 * directly, so a stream does not retain a chain of older tails. Compose compares snapshots
 * structurally, even when the producer already knows that only the tail has changed.
 */
internal class TailSnapshot<T>(
    private val prefix: List<T>,
    private val tail: List<T>,
) : AbstractList<T>(), RandomAccess {
    override val size = prefix.size + tail.size

    val prefixBeforeLast: List<T>? get() = prefix.takeIf { tail.size == 1 }

    override fun get(index: Int): T =
        if (index < prefix.size) prefix[index] else tail[index - prefix.size]

    override fun equals(other: Any?): Boolean =
        if (other is TailSnapshot<*> && prefix === other.prefix) tail == other.tail
        else super.equals(other)

    fun sharesAllButLast(other: List<*>): Boolean =
        other is TailSnapshot<*> && prefix === other.prefix && tail.size == 1 && other.tail.size == 1

    companion object {
        // The initial source may be a mutable work buffer. Copy its prefix just once.
        fun <T> replacingLast(source: List<T>, last: T): TailSnapshot<T> {
            require(source.isNotEmpty())
            val prefix = if (source is TailSnapshot && source.tail.size == 1) source.prefix
                else source.dropLast(1)
            return TailSnapshot(prefix, listOf(last))
        }
    }
}
