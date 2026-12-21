package wtf.mazy.peel.media

data class VideoSize(val width: Int, val height: Int) {
    fun isWiderThan(other: VideoSize): Boolean = width.toLong() * other.height > other.width.toLong() * height

    companion object {
        fun of(width: Long, height: Long): VideoSize? =
            if (width > 0 && height > 0) VideoSize(width.toInt(), height.toInt()) else null
    }
}
