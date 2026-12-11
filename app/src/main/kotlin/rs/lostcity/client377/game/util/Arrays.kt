package rs.lostcity.client377.game.util

/**
 * Port of `util/Arrays.ts` — the TypedArray factories become array
 * constructors ([Array] / [IntArray] / [ByteArray] of the same shape and
 * default values).
 */
object Arrays {

    inline fun <reified T> typed1d(length: Int, defaultValue: T): Array<T> = Array(length) { defaultValue }

    inline fun <reified T> typed2d(length: Int, width: Int, defaultValue: T): Array<Array<T>> =
        Array(length) { Array(width) { defaultValue } }

    inline fun <reified T> typed3d(length: Int, width: Int, height: Int, defaultValue: T): Array<Array<Array<T>>> =
        Array(length) { Array(width) { Array(height) { defaultValue } } }

    inline fun <reified T> typed4d(length: Int, width: Int, height: Int, space: Int, defaultValue: T): Array<Array<Array<Array<T>>>> =
        Array(length) { Array(width) { Array(height) { Array(space) { defaultValue } } } }

    fun uint8Array3d(length: Int, width: Int, height: Int): Array<Array<ByteArray>> =
        Array(length) { Array(width) { ByteArray(height) } }

    fun int32Array2d(length: Int, width: Int): Array<IntArray> = Array(length) { IntArray(width) }

    fun int32Array3d(length: Int, width: Int, height: Int): Array<Array<IntArray>> =
        Array(length) { Array(width) { IntArray(height) } }
}
