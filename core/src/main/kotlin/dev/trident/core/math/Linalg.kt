package dev.trident.core.math

import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 三维向量。世界坐标系采用 ENU（x 东, y 北, z 天）。
 */
data class Vec3(val x: Double, val y: Double, val z: Double) {

    operator fun plus(o: Vec3) = Vec3(x + o.x, y + o.y, z + o.z)
    operator fun minus(o: Vec3) = Vec3(x - o.x, y - o.y, z - o.z)
    operator fun times(s: Double) = Vec3(x * s, y * s, z * s)
    operator fun div(s: Double) = Vec3(x / s, y / s, z / s)
    operator fun unaryMinus() = Vec3(-x, -y, -z)

    infix fun dot(o: Vec3): Double = x * o.x + y * o.y + z * o.z
    infix fun cross(o: Vec3) = Vec3(y * o.z - z * o.y, z * o.x - x * o.z, x * o.y - y * o.x)

    fun norm(): Double = sqrt(x * x + y * y + z * z)
    fun norm2(): Double = x * x + y * y + z * z
    fun normalized(): Vec3 {
        val n = norm()
        return if (n < 1e-12) ZERO else Vec3(x / n, y / n, z / n)
    }

    /** 水平分量（忽略高程）。 */
    val planar: Vec3 get() = Vec3(x, y, 0.0)

    fun hNorm(): Double = sqrt(x * x + y * y)

    fun isFinite(): Boolean = x.isFinite() && y.isFinite() && z.isFinite()

    companion object {
        val ZERO = Vec3(0.0, 0.0, 0.0)
        val UP = Vec3(0.0, 0.0, 1.0)
        fun of(x: Double, y: Double, z: Double) = Vec3(x, y, z)
    }
}

/**
 * 3x3 矩阵，行主序。
 */
class M3 private constructor(private val a: DoubleArray) {

    constructor() : this(DoubleArray(9))

    operator fun get(i: Int, j: Int): Double = a[i * 3 + j]
    operator fun set(i: Int, j: Int, v: Double) { a[i * 3 + j] = v }

    operator fun times(o: M3): M3 {
        val r = M3()
        for (i in 0 until 3) for (j in 0 until 3) {
            var s = 0.0
            for (k in 0 until 3) s += a[i * 3 + k] * o.a[k * 3 + j]
            r.a[i * 3 + j] = s
        }
        return r
    }

    operator fun times(v: Vec3): Vec3 = Vec3(
        a[0] * v.x + a[1] * v.y + a[2] * v.z,
        a[3] * v.x + a[4] * v.y + a[5] * v.z,
        a[6] * v.x + a[7] * v.y + a[8] * v.z
    )

    operator fun plus(o: M3): M3 { val r = M3(); for (i in a.indices) r.a[i] = a[i] + o.a[i]; return r }
    operator fun minus(o: M3): M3 { val r = M3(); for (i in a.indices) r.a[i] = a[i] - o.a[i]; return r }
    operator fun times(s: Double): M3 { val r = M3(); for (i in a.indices) r.a[i] = a[i] * s; return r }

    fun t(): M3 {
        val r = M3()
        for (i in 0 until 3) for (j in 0 until 3) r[i, j] = this[j, i]
        return r
    }

    fun copy(): M3 { val r = M3(); a.copyInto(r.a); return r }

    override fun toString(): String = (0 until 3).joinToString("\n") { i ->
        (0 until 3).joinToString(" ") { j -> String.format("%8.4f", this[i, j]) }
    }

    companion object {
        fun identity(): M3 {
            val m = M3()
            m[0, 0] = 1.0; m[1, 1] = 1.0; m[2, 2] = 1.0
            return m
        }

        fun fromRows(
            r0: DoubleArray, r1: DoubleArray, r2: DoubleArray
        ): M3 {
            val m = M3()
            for (j in 0 until 3) { m[0, j] = r0[j]; m[1, j] = r1[j]; m[2, j] = r2[j] }
            return m
        }

        fun skew(v: Vec3): M3 {
            val m = M3()
            m[0, 1] = -v.z; m[0, 2] = v.y
            m[1, 0] = v.z; m[1, 2] = -v.x
            m[2, 0] = -v.y; m[2, 1] = v.x
            return m
        }

        fun axisAngle(axis: Vec3, angle: Double): M3 {
            val u = axis.normalized()
            val c = cos(angle)
            val s = sin(angle)
            val t = 1.0 - c
            return fromRows(
                doubleArrayOf(t * u.x * u.x + c, t * u.x * u.y - s * u.z, t * u.x * u.z + s * u.y),
                doubleArrayOf(t * u.x * u.y + s * u.z, t * u.y * u.y + c, t * u.y * u.z - s * u.x),
                doubleArrayOf(t * u.x * u.z - s * u.y, t * u.y * u.z + s * u.x, t * u.z * u.z + c)
            )
        }

        fun fromQuat(q: Quat): M3 = q.toM3()
    }
}

/**
 * 四元数 (w, x, y, z)，单位四元数表示 body->world 旋转。
 */
data class Quat(val w: Double, val x: Double, val y: Double, val z: Double) {

    fun norm(): Double = sqrt(w * w + x * x + y * y + z * z)

    fun normalized(): Quat {
        val n = norm()
        return if (n < 1e-12) IDENTITY else Quat(w / n, x / n, y / n, z / n)
    }

    fun conj(): Quat = Quat(w, -x, -y, -z)

    /** this * o */
    fun mul(o: Quat): Quat = Quat(
        w * o.w - x * o.x - y * o.y - z * o.z,
        w * o.x + x * o.w + y * o.z - z * o.y,
        w * o.y - x * o.z + y * o.w + z * o.x,
        w * o.z + x * o.y - y * o.x + z * o.w
    )

    fun toM3(): M3 {
        val n = norm()
        val ww = w / n
        val xx = x / n
        val yy = y / n
        val zz = z / n
        return M3.fromRows(
            doubleArrayOf(1 - 2 * (yy * yy + zz * zz), 2 * (xx * yy - ww * zz), 2 * (xx * zz + ww * yy)),
            doubleArrayOf(2 * (xx * yy + ww * zz), 1 - 2 * (xx * xx + zz * zz), 2 * (yy * zz - ww * xx)),
            doubleArrayOf(2 * (xx * zz - ww * yy), 2 * (yy * zz + ww * xx), 1 - 2 * (xx * xx + yy * yy))
        )
    }

    /** 旋转向量（轴角，弧度）。 */
    fun rotVec(): Vec3 {
        val q = if (w < 0) Quat(-w, -x, -y, -z) else this
        val v = Vec3(q.x, q.y, q.z)
        val n = v.norm()
        if (n < 1e-12) return Vec3(2 * q.x, 2 * q.y, 2 * q.z)
        val ang = 2.0 * atan2(n, q.w)
        return v * (ang / n)
    }

    companion object {
        val IDENTITY = Quat(1.0, 0.0, 0.0, 0.0)

        /** 由旋转向量（轴角）构造，小角度时数值稳定。 */
        fun fromRotVec(rv: Vec3): Quat {
            val th = rv.norm()
            if (th < 1e-10) return Quat(1.0, rv.x / 2, rv.y / 2, rv.z / 2).normalized()
            val axis = rv / th
            val s = sin(th / 2)
            return Quat(cos(th / 2), axis.x * s, axis.y * s, axis.z * s)
        }

        fun fromAxisAngle(axis: Vec3, angle: Double): Quat {
            val u = axis.normalized()
            val s = sin(angle / 2)
            return Quat(cos(angle / 2), u.x * s, u.y * s, u.z * s)
        }

        /** R = Rz(yaw) * Ry(pitch) * Rx(roll)，ENU 世界系。 */
        fun fromYawPitchRoll(yaw: Double, pitch: Double, roll: Double): Quat {
            val cz = cos(yaw / 2); val sz = sin(yaw / 2)
            val cy = cos(pitch / 2); val sy = sin(pitch / 2)
            val cx = cos(roll / 2); val sx = sin(roll / 2)
            return Quat(
                cz * cy * cx + sz * sy * sx,
                cz * cy * sx - sz * sy * cx,
                cz * sy * cx + sz * cy * sx,
                sz * cy * cx - cz * sy * sx
            ).normalized()
        }
    }
}

/** 欧拉角提取：返回 Vec3(yaw, pitch, roll)。 */
fun M3.toEuler(): Vec3 {
    val yaw = atan2(this[1, 0], this[0, 0])
    val pitch = asin((-this[2, 0]).coerceIn(-1.0, 1.0))
    val roll = atan2(this[2, 1], this[2, 2])
    return Vec3(yaw, pitch, roll)
}

fun wrapAngle(a: Double): Double {
    // 用取整公式而非 while 循环：数值失控时 while 版本会变成死循环
    if (!a.isFinite()) return 0.0
    return a - 2.0 * kotlin.math.PI * Math.rint(a / (2.0 * kotlin.math.PI))
}

/**
 * 动态尺寸矩阵，用于 EKF 的协方差与雅可比。
 */
class Mat(val rows: Int, val cols: Int) {

    val a: DoubleArray = DoubleArray(rows * cols)

    init {
        require(rows > 0 && cols > 0) { "bad matrix size" }
    }

    operator fun get(i: Int, j: Int): Double = a[i * cols + j]
    operator fun set(i: Int, j: Int, v: Double) { a[i * cols + j] = v }

    fun setRow(i: Int, values: DoubleArray) {
        for (j in 0 until cols) a[i * cols + j] = values[j]
    }

    operator fun times(o: Mat): Mat {
        require(cols == o.rows) { "dim mismatch ${rows}x$cols * ${o.rows}x${o.cols}" }
        val r = Mat(rows, o.cols)
        for (i in 0 until rows) {
            val ri = i * cols
            val ro = i * o.cols
            for (k in 0 until cols) {
                val v = a[ri + k]
                if (v == 0.0) continue
                val ok = k * o.cols
                for (j in 0 until o.cols) r.a[ro + j] += v * o.a[ok + j]
            }
        }
        return r
    }

    operator fun times(v: DoubleArray): DoubleArray {
        require(cols == v.size)
        val r = DoubleArray(rows)
        for (i in 0 until rows) {
            var s = 0.0
            for (k in 0 until cols) s += a[i * cols + k] * v[k]
            r[i] = s
        }
        return r
    }

    operator fun plus(o: Mat): Mat {
        val r = Mat(rows, cols)
        for (i in a.indices) r.a[i] = a[i] + o.a[i]
        return r
    }

    operator fun minus(o: Mat): Mat {
        val r = Mat(rows, cols)
        for (i in a.indices) r.a[i] = a[i] - o.a[i]
        return r
    }

    operator fun times(s: Double): Mat {
        val r = Mat(rows, cols)
        for (i in a.indices) r.a[i] = a[i] * s
        return r
    }

    fun t(): Mat {
        val r = Mat(cols, rows)
        for (i in 0 until rows) for (j in 0 until cols) r[j, i] = this[i, j]
        return r
    }

    fun copy(): Mat {
        val r = Mat(rows, cols)
        a.copyInto(r.a)
        return r
    }

    fun symmetrize(): Mat {
        val r = Mat(rows, cols)
        for (i in 0 until rows) for (j in 0 until cols) r[i, j] = 0.5 * (this[i, j] + this[j, i])
        return r
    }

    fun trace(): Double {
        var s = 0.0
        for (i in 0 until minOf(rows, cols)) s += this[i, i]
        return s
    }

    fun inverse(): Mat {
        require(rows == cols) { "inverse requires square" }
        val n = rows
        val w = Mat(n, 2 * n)
        for (i in 0 until n) {
            for (j in 0 until n) w[i, j] = this[i, j]
            w[i, n + i] = 1.0
        }
        for (c in 0 until n) {
            var piv = c
            var best = abs(w[c, c])
            for (r in c + 1 until n) {
                val v = abs(w[r, c])
                if (v > best) { best = v; piv = r }
            }
            require(best > 1e-13) { "matrix singular" }
            if (piv != c) {
                for (j in 0 until 2 * n) { val tmp = w[c, j]; w[c, j] = w[piv, j]; w[piv, j] = tmp }
            }
            val d = w[c, c]
            for (j in 0 until 2 * n) w[c, j] /= d
            for (r in 0 until n) {
                if (r == c) continue
                val f = w[r, c]
                if (f == 0.0) continue
                for (j in 0 until 2 * n) w[r, j] -= f * w[c, j]
            }
        }
        val inv = Mat(n, n)
        for (i in 0 until n) for (j in 0 until n) inv[i, j] = w[i, n + j]
        return inv
    }

    companion object {
        fun zeros(r: Int, c: Int) = Mat(r, c)

        fun identity(n: Int): Mat {
            val m = Mat(n, n)
            for (i in 0 until n) m[i, i] = 1.0
            return m
        }

        fun diag(d: DoubleArray): Mat {
            val m = Mat(d.size, d.size)
            for (i in d.indices) m[i, i] = d[i]
            return m
        }
    }
}
