package com.example.model

import com.example.network.ArCorePoseRecord
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 3D Environment Raycaster & Walking Trajectory Simulator for Demo Mode.
 * Simulates multiple real-world environments:
 * 1. Multi-Room 3D House (Living Room, Hallway, Kitchen, Bedroom)
 * 2. Forest Trail & Dense Trees (Woodland walk with tree trunks, foliage canopy & terrain)
 * 3. Oil Refinery & Industrial Plant (Storage tanks, pipe networks & metallic columns)
 */
object House3DSimulator {

    data class Ray3D(
        val originX: Float, val originY: Float, val originZ: Float,
        val dirX: Float, val dirY: Float, val dirZ: Float
    )

    data class AABB(
        val minX: Float, val maxX: Float,
        val minY: Float, val maxY: Float,
        val minZ: Float, val maxZ: Float
    )

    // --- HOUSE GEOMETRY ---
    private const val HOUSE_FLOOR_Y = -0.85f
    private const val HOUSE_CEIL_Y = 1.65f
    private const val HOUSE_MIN_X = -3.5f
    private const val HOUSE_MAX_X = 3.5f
    private const val HOUSE_MIN_Z = -4.0f
    private const val HOUSE_MAX_Z = 4.5f

    private val sofa = AABB(1.2f, 3.0f, -0.85f, -0.35f, 1.8f, 2.8f)
    private val coffeeTable = AABB(-0.5f, 0.8f, -0.85f, -0.55f, 2.0f, 3.0f)
    private val tvConsole = AABB(-3.4f, -3.0f, -0.85f, -0.20f, 1.0f, 3.5f)
    private val kitchenIsland = AABB(1.8f, 3.2f, -0.85f, -0.05f, -3.5f, -1.0f)
    private val bed = AABB(-3.2f, -1.8f, -0.85f, -0.35f, -3.5f, -1.5f)
    private val houseFurnitureList = listOf(sofa, coffeeTable, tvConsole, kitchenIsland, bed)

    // --- FOREST GEOMETRY ---
    private class Tree(val cx: Float, val cz: Float, val trunkRadius: Float, val canopyRadius: Float)
    private val forestTrees = listOf(
        Tree(-2.5f, 3.0f, 0.35f, 1.8f),
        Tree(1.8f, 4.2f, 0.40f, 2.0f),
        Tree(-4.0f, 0.5f, 0.45f, 2.2f),
        Tree(3.2f, 1.0f, 0.30f, 1.6f),
        Tree(-1.5f, -2.5f, 0.38f, 1.9f),
        Tree(2.5f, -3.8f, 0.42f, 2.1f),
        Tree(-3.8f, -5.5f, 0.50f, 2.4f),
        Tree(0.8f, -6.2f, 0.35f, 1.7f),
        Tree(-5.0f, 6.0f, 0.40f, 2.0f),
        Tree(4.5f, 5.5f, 0.32f, 1.6f),
        Tree(5.2f, -1.5f, 0.45f, 2.2f),
        Tree(-5.5f, -1.8f, 0.38f, 1.9f),
        Tree(0.0f, 7.5f, 0.42f, 2.1f),
        Tree(-2.0f, -8.0f, 0.48f, 2.3f)
    )

    private class Rock(val cx: Float, val cy: Float, val cz: Float, val radius: Float)
    private val forestRocks = listOf(
        Rock(-1.0f, -0.6f, 2.0f, 0.55f),
        Rock(1.2f, -0.65f, -1.0f, 0.60f),
        Rock(-2.2f, -0.55f, -4.0f, 0.70f),
        Rock(2.0f, -0.60f, -5.5f, 0.50f)
    )

    // --- REFINERY / FACTORY GEOMETRY ---
    private class OilTank(val cx: Float, val cz: Float, val radius: Float, val yMin: Float, val yMax: Float)
    private val refineryTanks = listOf(
        OilTank(-4.2f, 2.5f, 2.4f, -0.85f, 3.6f),
        OilTank(4.5f, -1.8f, 2.2f, -0.85f, 3.6f),
        OilTank(-3.8f, -5.0f, 2.6f, -0.85f, 3.6f),
        OilTank(3.8f, 5.2f, 2.0f, -0.85f, 3.6f)
    )

    // Steel support columns (AABBs)
    private val refineryColumns = listOf(
        AABB(-2.15f, -1.85f, -0.85f, 4.2f, 3.85f, 4.15f),
        AABB(1.85f, 2.15f, -0.85f, 4.2f, 3.85f, 4.15f),
        AABB(-2.15f, -1.85f, -0.85f, 4.2f, -0.15f, 0.15f),
        AABB(1.85f, 2.15f, -0.85f, 4.2f, -0.15f, 0.15f),
        AABB(-2.15f, -1.85f, -0.85f, 4.2f, -4.15f, -3.85f),
        AABB(1.85f, 2.15f, -0.85f, 4.2f, -4.15f, -3.85f),
        AABB(-2.15f, -1.85f, -0.85f, 4.2f, -7.15f, -6.85f),
        AABB(1.85f, 2.15f, -0.85f, 4.2f, -7.15f, -6.85f)
    )

    /**
     * Computes the 6-DoF phone camera pose at a given timestamp (seconds).
     */
    fun getPhonePoseAtTime(
        timeSeconds: Double
    ): ArCorePoseRecord {
        val waypoints = arrayOf(
            floatArrayOf(0.0f, 0.0f, 2.5f, 0.0f),      // Living room start
            floatArrayOf(1.2f, 0.0f, 2.6f, 45.0f),     // Looking at sofa
            floatArrayOf(0.0f, 0.0f, 0.4f, 180.0f),    // Walking toward hallway
            floatArrayOf(2.0f, 0.0f, -2.0f, 90.0f),    // Kitchen facing counter
            floatArrayOf(0.0f, 0.0f, -1.5f, 270.0f),   // Hallway heading to bedroom
            floatArrayOf(-2.0f, 0.0f, -2.0f, 270.0f),  // Bedroom facing bed
            floatArrayOf(0.0f, 0.0f, 0.8f, 0.0f),      // Heading back to living room
            floatArrayOf(0.0f, 0.0f, 2.5f, 0.0f)       // Living room center
        )

        val cycleSec = 35.0
        val tNorm = ((timeSeconds % cycleSec) / cycleSec).toFloat()

        val numSegs = waypoints.size - 1
        val scaledT = tNorm * numSegs
        val segIndex = scaledT.toInt().coerceIn(0, numSegs - 1)
        val alpha = scaledT - segIndex

        val wpCurr = waypoints[segIndex]
        val wpNext = waypoints[segIndex + 1]

        // Smooth cosine interpolation
        val smoothAlpha = (1.0f - cos(alpha * PI.toFloat())) * 0.5f

        val posX = wpCurr[0] + (wpNext[0] - wpCurr[0]) * smoothAlpha
        val posZ = wpCurr[2] + (wpNext[2] - wpCurr[2]) * smoothAlpha

        // Natural walking vertical bounce (~2.5 cm amplitude)
        val stepBounce = 0.025f * sin((timeSeconds * 3.5 * PI).toFloat())
        val posY = wpCurr[1] + (wpNext[1] - wpCurr[1]) * smoothAlpha + stepBounce

        // Yaw angle interpolation
        var yawCurr = wpCurr[3]
        var yawNext = wpNext[3]
        if (yawNext - yawCurr > 180f) yawNext -= 360f
        if (yawNext - yawCurr < -180f) yawNext += 360f
        val yaw = yawCurr + (yawNext - yawCurr) * smoothAlpha

        val pitch = 3.0f * sin((timeSeconds * 3.5 * PI).toFloat())
        val roll = 1.5f * cos((timeSeconds * 3.5 * PI).toFloat())

        val quat = eulerToQuaternion(
            Math.toRadians(roll.toDouble()).toFloat(),
            Math.toRadians(pitch.toDouble()).toFloat(),
            Math.toRadians(yaw.toDouble()).toFloat()
        )

        val timeNs = (timeSeconds * 1_000_000_000.0).toLong()
        return ArCorePoseRecord(timeNs, floatArrayOf(posX, posY, posZ), quat)
    }

    /**
     * Raycasts a LiDAR beam in 3D world space against the house environment.
     */
    fun raycastEnvironment(ray: Ray3D): Float {
        return raycastHouse(ray)
    }

    /**
     * Raycasts against Multi-Room House surfaces.
     */
    fun raycastHouse(ray: Ray3D): Float {
        var minDistance = 12.0f

        // 1. Floor Y = HOUSE_FLOOR_Y
        if (ray.dirY < -0.001f) {
            val t = (HOUSE_FLOOR_Y - ray.originY) / ray.dirY
            if (t in 0.15f..minDistance) {
                val hitX = ray.originX + t * ray.dirX
                val hitZ = ray.originZ + t * ray.dirZ
                if (hitX in HOUSE_MIN_X..HOUSE_MAX_X && hitZ in HOUSE_MIN_Z..HOUSE_MAX_Z) {
                    minDistance = t
                }
            }
        }

        // 2. Ceiling Y = HOUSE_CEIL_Y
        if (ray.dirY > 0.001f) {
            val t = (HOUSE_CEIL_Y - ray.originY) / ray.dirY
            if (t in 0.15f..minDistance) {
                val hitX = ray.originX + t * ray.dirX
                val hitZ = ray.originZ + t * ray.dirZ
                if (hitX in HOUSE_MIN_X..HOUSE_MAX_X && hitZ in HOUSE_MIN_Z..HOUSE_MAX_Z) {
                    minDistance = t
                }
            }
        }

        // 3. Outer Wall X = HOUSE_MIN_X
        if (ray.dirX < -0.001f) {
            val t = (HOUSE_MIN_X - ray.originX) / ray.dirX
            if (t in 0.15f..minDistance) {
                val hitY = ray.originY + t * ray.dirY
                val hitZ = ray.originZ + t * ray.dirZ
                if (hitY in HOUSE_FLOOR_Y..HOUSE_CEIL_Y && hitZ in HOUSE_MIN_Z..HOUSE_MAX_Z) {
                    minDistance = t
                }
            }
        }

        // 4. Outer Wall X = HOUSE_MAX_X
        if (ray.dirX > 0.001f) {
            val t = (HOUSE_MAX_X - ray.originX) / ray.dirX
            if (t in 0.15f..minDistance) {
                val hitY = ray.originY + t * ray.dirY
                val hitZ = ray.originZ + t * ray.dirZ
                if (hitY in HOUSE_FLOOR_Y..HOUSE_CEIL_Y && hitZ in HOUSE_MIN_Z..HOUSE_MAX_Z) {
                    minDistance = t
                }
            }
        }

        // 5. Outer Wall Z = HOUSE_MIN_Z
        if (ray.dirZ < -0.001f) {
            val t = (HOUSE_MIN_Z - ray.originZ) / ray.dirZ
            if (t in 0.15f..minDistance) {
                val hitX = ray.originX + t * ray.dirX
                val hitY = ray.originY + t * ray.dirY
                if (hitY in HOUSE_FLOOR_Y..HOUSE_CEIL_Y && hitX in HOUSE_MIN_X..HOUSE_MAX_X) {
                    minDistance = t
                }
            }
        }

        // 6. Outer Wall Z = HOUSE_MAX_Z
        if (ray.dirZ > 0.001f) {
            val t = (HOUSE_MAX_Z - ray.originZ) / ray.dirZ
            if (t in 0.15f..minDistance) {
                val hitX = ray.originX + t * ray.dirX
                val hitY = ray.originY + t * ray.dirY
                if (hitY in HOUSE_FLOOR_Y..HOUSE_CEIL_Y && hitX in HOUSE_MIN_X..HOUSE_MAX_X) {
                    minDistance = t
                }
            }
        }

        // 7. Interior Wall Z = 0.0 (Doorway 1)
        if (abs(ray.dirZ) > 0.001f) {
            val t = (0.0f - ray.originZ) / ray.dirZ
            if (t in 0.15f..minDistance) {
                val hitX = ray.originX + t * ray.dirX
                val hitY = ray.originY + t * ray.dirY
                if (hitY in HOUSE_FLOOR_Y..HOUSE_CEIL_Y && hitX in HOUSE_MIN_X..HOUSE_MAX_X) {
                    val isDoorway = (hitX in -0.85f..0.85f) && (hitY in HOUSE_FLOOR_Y..1.25f)
                    if (!isDoorway) minDistance = t
                }
            }
        }

        // 8. Interior Wall X = 0.0 (Doorway 2)
        if (abs(ray.dirX) > 0.001f) {
            val t = (0.0f - ray.originX) / ray.dirX
            if (t in 0.15f..minDistance) {
                val hitY = ray.originY + t * ray.dirY
                val hitZ = ray.originZ + t * ray.dirZ
                if (hitY in HOUSE_FLOOR_Y..HOUSE_CEIL_Y && hitZ in -4.0f..0.0f) {
                    val isDoorway = (hitZ in -2.2f..-1.0f) && (hitY in HOUSE_FLOOR_Y..1.25f)
                    if (!isDoorway) minDistance = t
                }
            }
        }

        // 9. Furniture Boxes
        for (box in houseFurnitureList) {
            val tBox = rayAabbIntersect(ray, box)
            if (tBox in 0.15f..minDistance) {
                minDistance = tBox
            }
        }

        val noise = ((Math.random() - 0.5) * 0.016).toFloat()
        return (minDistance + noise).coerceIn(0.15f, 12.0f)
    }

    /**
     * Raycasts against Forest Woodland Trail (Tree Trunks, Foliage Canopy, Terrain & Rocks).
     */
    fun raycastForest(ray: Ray3D): Float {
        var minDistance = 12.0f

        // 1. Terrain Ground Plane Y = -0.85f
        if (ray.dirY < -0.001f) {
            val t = (-0.85f - ray.originY) / ray.dirY
            if (t in 0.15f..minDistance) {
                minDistance = t
            }
        }

        // 2. Tree Trunks (Vertical Cylinders)
        for (tree in forestTrees) {
            val tTrunk = rayCylinderVerticalIntersect(ray, tree.cx, tree.cz, tree.trunkRadius, -0.85f, 3.8f)
            if (tTrunk in 0.15f..minDistance) {
                minDistance = tTrunk
            }

            // Tree Foliage Canopy Clusters (Spheres at top of trees)
            val tCanopy = raySphereIntersect(ray, tree.cx, 3.2f, tree.cz, tree.canopyRadius)
            if (tCanopy in 0.15f..minDistance) {
                minDistance = tCanopy
            }
        }

        // 3. Rock Outcrops
        for (rock in forestRocks) {
            val tRock = raySphereIntersect(ray, rock.cx, rock.cy, rock.cz, rock.radius)
            if (tRock in 0.15f..minDistance) {
                minDistance = tRock
            }
        }

        val noise = ((Math.random() - 0.5) * 0.020).toFloat()
        return (minDistance + noise).coerceIn(0.15f, 12.0f)
    }

    /**
     * Raycasts against Oil Refinery & Industrial Plant (Storage Tanks, Pipes & Steel Columns).
     */
    fun raycastRefinery(ray: Ray3D): Float {
        var minDistance = 12.0f

        // 1. Concrete Floor Y = -0.85f
        if (ray.dirY < -0.001f) {
            val t = (-0.85f - ray.originY) / ray.dirY
            if (t in 0.15f..minDistance) {
                minDistance = t
            }
        }

        // 2. High Industrial Roof Y = 4.2f
        if (ray.dirY > 0.001f) {
            val t = (4.2f - ray.originY) / ray.dirY
            if (t in 0.15f..minDistance) {
                minDistance = t
            }
        }

        // 3. Giant Oil Storage Tanks
        for (tank in refineryTanks) {
            val tTank = rayCylinderVerticalIntersect(ray, tank.cx, tank.cz, tank.radius, tank.yMin, tank.yMax)
            if (tTank in 0.15f..minDistance) {
                minDistance = tTank
            }
        }

        // 4. Pipe Network Runs
        // Horizontal pipe along X at Z=1.5, Y=0.8
        val tPipe1 = rayCylinderHorizontalXIntersect(ray, yc = 0.8f, zc = 1.5f, radius = 0.18f, xMin = -6.0f, xMax = 6.0f)
        if (tPipe1 in 0.15f..minDistance) minDistance = tPipe1

        // Horizontal pipe along X at Z=1.5, Y=1.8
        val tPipe2 = rayCylinderHorizontalXIntersect(ray, yc = 1.8f, zc = 1.5f, radius = 0.22f, xMin = -6.0f, xMax = 6.0f)
        if (tPipe2 in 0.15f..minDistance) minDistance = tPipe2

        // Horizontal pipe along Z at X=-1.8, Y=1.2
        val tPipe3 = rayCylinderHorizontalZIntersect(ray, xc = -1.8f, yc = 1.2f, radius = 0.20f, zMin = -7.0f, zMax = 7.0f)
        if (tPipe3 in 0.15f..minDistance) minDistance = tPipe3

        // Horizontal pipe along Z at X=2.0, Y=2.0
        val tPipe4 = rayCylinderHorizontalZIntersect(ray, xc = 2.0f, yc = 2.0f, radius = 0.25f, zMin = -7.0f, zMax = 7.0f)
        if (tPipe4 in 0.15f..minDistance) minDistance = tPipe4

        // Main overhead feeder pipe along Z at X=0.0, Y=3.2
        val tPipe5 = rayCylinderHorizontalZIntersect(ray, xc = 0.0f, yc = 3.2f, radius = 0.35f, zMin = -7.0f, zMax = 7.0f)
        if (tPipe5 in 0.15f..minDistance) minDistance = tPipe5

        // Vertical riser pipes
        val tRiser1 = rayCylinderVerticalIntersect(ray, cx = -1.8f, cz = 1.5f, radius = 0.15f, yMin = -0.85f, yMax = 3.5f)
        if (tRiser1 in 0.15f..minDistance) minDistance = tRiser1

        val tRiser2 = rayCylinderVerticalIntersect(ray, cx = 2.0f, cz = -1.8f, radius = 0.18f, yMin = -0.85f, yMax = 3.5f)
        if (tRiser2 in 0.15f..minDistance) minDistance = tRiser2

        // 5. Steel Structural I-Beam Columns
        for (col in refineryColumns) {
            val tCol = rayAabbIntersect(ray, col)
            if (tCol in 0.15f..minDistance) {
                minDistance = tCol
            }
        }

        val noise = ((Math.random() - 0.5) * 0.012).toFloat()
        return (minDistance + noise).coerceIn(0.15f, 12.0f)
    }

    // --- INTERSECTION HELPERS ---

    private fun rayCylinderVerticalIntersect(
        ray: Ray3D, cx: Float, cz: Float, radius: Float, yMin: Float, yMax: Float
    ): Float {
        val dx = ray.dirX; val dz = ray.dirZ
        val a = dx * dx + dz * dz
        if (a < 1e-6f) return Float.MAX_VALUE

        val ox = ray.originX - cx
        val oz = ray.originZ - cz
        val b = 2.0f * (ox * dx + oz * dz)
        val c = ox * ox + oz * oz - radius * radius

        val discr = b * b - 4.0f * a * c
        if (discr < 0.0f) return Float.MAX_VALUE

        val sqrtD = sqrt(discr)
        val t1 = (-b - sqrtD) / (2.0f * a)
        if (t1 > 0.15f) {
            val yHit = ray.originY + t1 * ray.dirY
            if (yHit in yMin..yMax) return t1
        }

        val t2 = (-b + sqrtD) / (2.0f * a)
        if (t2 > 0.15f) {
            val yHit = ray.originY + t2 * ray.dirY
            if (yHit in yMin..yMax) return t2
        }

        return Float.MAX_VALUE
    }

    private fun rayCylinderHorizontalXIntersect(
        ray: Ray3D, yc: Float, zc: Float, radius: Float, xMin: Float, xMax: Float
    ): Float {
        val dy = ray.dirY; val dz = ray.dirZ
        val a = dy * dy + dz * dz
        if (a < 1e-6f) return Float.MAX_VALUE

        val oy = ray.originY - yc
        val oz = ray.originZ - zc
        val b = 2.0f * (oy * dy + oz * dz)
        val c = oy * oy + oz * oz - radius * radius

        val discr = b * b - 4.0f * a * c
        if (discr < 0.0f) return Float.MAX_VALUE

        val sqrtD = sqrt(discr)
        val t1 = (-b - sqrtD) / (2.0f * a)
        if (t1 > 0.15f) {
            val xHit = ray.originX + t1 * ray.dirX
            if (xHit in xMin..xMax) return t1
        }

        val t2 = (-b + sqrtD) / (2.0f * a)
        if (t2 > 0.15f) {
            val xHit = ray.originX + t2 * ray.dirX
            if (xHit in xMin..xMax) return t2
        }

        return Float.MAX_VALUE
    }

    private fun rayCylinderHorizontalZIntersect(
        ray: Ray3D, xc: Float, yc: Float, radius: Float, zMin: Float, zMax: Float
    ): Float {
        val dx = ray.dirX; val dy = ray.dirY
        val a = dx * dx + dy * dy
        if (a < 1e-6f) return Float.MAX_VALUE

        val ox = ray.originX - xc
        val oy = ray.originY - yc
        val b = 2.0f * (ox * dx + oy * dy)
        val c = ox * ox + oy * oy - radius * radius

        val discr = b * b - 4.0f * a * c
        if (discr < 0.0f) return Float.MAX_VALUE

        val sqrtD = sqrt(discr)
        val t1 = (-b - sqrtD) / (2.0f * a)
        if (t1 > 0.15f) {
            val zHit = ray.originZ + t1 * ray.dirZ
            if (zHit in zMin..zMax) return t1
        }

        val t2 = (-b + sqrtD) / (2.0f * a)
        if (t2 > 0.15f) {
            val zHit = ray.originZ + t2 * ray.dirZ
            if (zHit in zMin..zMax) return t2
        }

        return Float.MAX_VALUE
    }

    private fun raySphereIntersect(
        ray: Ray3D, cx: Float, cy: Float, cz: Float, radius: Float
    ): Float {
        val ox = ray.originX - cx
        val oy = ray.originY - cy
        val oz = ray.originZ - cz

        val b = 2.0f * (ox * ray.dirX + oy * ray.dirY + oz * ray.dirZ)
        val c = ox * ox + oy * oy + oz * oz - radius * radius

        val discr = b * b - 4.0f * c
        if (discr < 0.0f) return Float.MAX_VALUE

        val sqrtD = sqrt(discr)
        val t1 = (-b - sqrtD) * 0.5f
        if (t1 > 0.15f) return t1

        val t2 = (-b + sqrtD) * 0.5f
        if (t2 > 0.15f) return t2

        return Float.MAX_VALUE
    }

    private fun rayAabbIntersect(ray: Ray3D, box: AABB): Float {
        var tmin = (box.minX - ray.originX) / if (abs(ray.dirX) > 1e-6f) ray.dirX else 1e-6f
        var tmax = (box.maxX - ray.originX) / if (abs(ray.dirX) > 1e-6f) ray.dirX else 1e-6f
        if (tmin > tmax) { val tmp = tmin; tmin = tmax; tmax = tmp }

        var tymin = (box.minY - ray.originY) / if (abs(ray.dirY) > 1e-6f) ray.dirY else 1e-6f
        var tymax = (box.maxY - ray.originY) / if (abs(ray.dirY) > 1e-6f) ray.dirY else 1e-6f
        if (tymin > tymax) { val tmp = tymin; tymin = tymax; tymax = tmp }

        if ((tmin > tymax) || (tymin > tmax)) return Float.MAX_VALUE
        if (tymin > tmin) tmin = tymin
        if (tymax < tmax) tmax = tymax

        var tzmin = (box.minZ - ray.originZ) / if (abs(ray.dirZ) > 1e-6f) ray.dirZ else 1e-6f
        var tzmax = (box.maxZ - ray.originZ) / if (abs(ray.dirZ) > 1e-6f) ray.dirZ else 1e-6f
        if (tzmin > tzmax) { val tmp = tzmin; tzmin = tzmax; tzmax = tmp }

        if ((tmin > tzmax) || (tzmin > tmax)) return Float.MAX_VALUE
        if (tzmin > tmin) tmin = tzmin
        if (tzmax < tmax) tmax = tzmax

        return if (tmin > 0) tmin else Float.MAX_VALUE
    }

    fun rotateVectorByQuaternion(v: FloatArray, q: FloatArray): FloatArray {
        val qx = q[0]; val qy = q[1]; val qz = q[2]; val qw = q[3]
        val vx = v[0]; val vy = v[1]; val vz = v[2]

        val tx = 2.0f * (qy * vz - qz * vy)
        val ty = 2.0f * (qz * vx - qx * vz)
        val tz = 2.0f * (qx * vy - qy * vx)

        val rx = vx + qw * tx + (qy * tz - qz * ty)
        val ry = vy + qw * ty + (qz * tx - qx * tz)
        val rz = vz + qw * tz + (qx * ty - qy * tx)

        return floatArrayOf(rx, ry, rz)
    }

    fun multiplyQuaternions(q1: FloatArray, q2: FloatArray): FloatArray {
        val x1 = q1[0]; val y1 = q1[1]; val z1 = q1[2]; val w1 = q1[3]
        val x2 = q2[0]; val y2 = q2[1]; val z2 = q2[2]; val w2 = q2[3]

        return floatArrayOf(
            w1 * x2 + x1 * w2 + y1 * z2 - z1 * y2,
            w1 * y2 - x1 * z2 + y1 * w2 + z1 * x2,
            w1 * z2 + x1 * y2 - y1 * x2 + z1 * w2,
            w1 * w2 - x1 * x2 - y1 * y2 - z1 * z2
        )
    }

    fun eulerToQuaternion(roll: Float, pitch: Float, yaw: Float): FloatArray {
        val cr = cos(roll * 0.5f); val sr = sin(roll * 0.5f)
        val cp = cos(pitch * 0.5f); val sp = sin(pitch * 0.5f)
        val cy = cos(yaw * 0.5f); val sy = sin(yaw * 0.5f)

        val qw = cr * cp * cy + sr * sp * sy
        val qx = sr * cp * cy - cr * sp * sy
        val qy = cr * sp * cy + sr * cp * sy
        val qz = cr * cp * sy - sr * sp * cy

        return floatArrayOf(qx, qy, qz, qw)
    }
}
