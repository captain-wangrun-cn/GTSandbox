package work.wstudio.gtsandbox.physics;

import net.minecraft.util.Mth;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

/**
 * 3D 有向包围盒（Oriented Bounding Box, OBB）核心数学刚体：
 * - 以世界空间中心 {@code center}、半尺寸 {@code (hx, hy, hz)} 与三个单位正交局部轴
 *   {@code axisX, axisY, axisZ} 精确表示随骨骼 3D 任意旋转的固体碰撞体积；
 * - 提供标准 15 轴分离轴定理（SAT）计算任意实体 AABB 与本 OBB 的精确最小穿透向量（MTV）；
 * - 提供 OBB 局部坐标与世界坐标互转，用于玩家站在巨娘头顶/肩膀/手臂/大腿/后背上时的
 *   刚体公转+平移零抖动自由行走携带（Local-Space Delta Carrying）！
 */
public final class OrientedBox {

    public final String partId;
    public final BodyRegion region;
    public final Vec3 center;
    public final double hx;
    public final double hy;
    public final double hz;
    /** 局部 +X / +Y / +Z 轴在世界空间中的单位正交向量 */
    public final Vec3 axisX;
    public final Vec3 axisY;
    public final Vec3 axisZ;
    /** 快速粗筛用的世界空间紧致 AABB */
    public final AABB broadPhase;

    public enum BodyRegion {
        HEAD,
        SHOULDER,
        TORSO,
        ARM,
        LEG,
        FOOT
    }

    public record SatContact(
            Vec3 normal,       // 从 OBB 指向实体 AABB 的单位分离法线
            double depth,      // 最小穿透深度 (> 0)
            boolean standable  // 法线是否朝上足够平缓（可站立/行走斜面）
    ) {
    }

    /**
     * 世界点到本 OBB 表面的最近接触信息（供玩家攀爬巨娘身体时精准贴面、绕身横移与翻越顶沿）。
     */
    public record SurfaceContact(
            Vec3 surfacePoint, // OBB 表面最近点（世界坐标）
            Vec3 normal,       // 该表面朝外的单位法线（世界坐标）
            double distance    // 点到表面的非负距离（点在内部时为 0）
    ) {
    }

    public OrientedBox(String partId, BodyRegion region,
                       Vec3 center, double hx, double hy, double hz,
                       Vec3 axisX, Vec3 axisY, Vec3 axisZ) {
        this.partId = partId;
        this.region = region;
        this.center = center;
        this.hx = Math.max(0.05D, hx);
        this.hy = Math.max(0.05D, hy);
        this.hz = Math.max(0.05D, hz);
        this.axisX = axisX.normalize();
        this.axisY = axisY.normalize();
        this.axisZ = axisZ.normalize();

        // 计算精确世界紧致 AABB（各轴投影绝对值之和）
        double ex = Math.abs(this.axisX.x) * this.hx + Math.abs(this.axisY.x) * this.hy + Math.abs(this.axisZ.x) * this.hz;
        double ey = Math.abs(this.axisX.y) * this.hx + Math.abs(this.axisY.y) * this.hy + Math.abs(this.axisZ.y) * this.hz;
        double ez = Math.abs(this.axisX.z) * this.hx + Math.abs(this.axisY.z) * this.hy + Math.abs(this.axisZ.z) * this.hz;
        this.broadPhase = new AABB(
                center.x - ex, center.y - ey, center.z - ez,
                center.x + ex, center.y + ey, center.z + ez
        );
    }

    /**
     * 将世界坐标点变换到本 OBB 的局部坐标系（原点在 center，三轴为 axisX/Y/Z）。
     */
    public Vec3 worldToLocal(Vec3 worldPos) {
        double dx = worldPos.x - this.center.x;
        double dy = worldPos.y - this.center.y;
        double dz = worldPos.z - this.center.z;
        return new Vec3(
                dx * this.axisX.x + dy * this.axisX.y + dz * this.axisX.z,
                dx * this.axisY.x + dy * this.axisY.y + dz * this.axisY.z,
                dx * this.axisZ.x + dy * this.axisZ.y + dz * this.axisZ.z
        );
    }

    /**
     * 将本 OBB 局部坐标点变换回世界坐标。
     */
    public Vec3 localToWorld(Vec3 localPos) {
        return new Vec3(
                this.center.x + this.axisX.x * localPos.x + this.axisY.x * localPos.y + this.axisZ.x * localPos.z,
                this.center.y + this.axisX.y * localPos.x + this.axisY.y * localPos.y + this.axisZ.y * localPos.z,
                this.center.z + this.axisX.z * localPos.x + this.axisY.z * localPos.y + this.axisZ.z * localPos.z
        );
    }

    /**
     * 返回本 OBB 的 8 个世界空间顶点（供 F3+B 调试线框渲染）。
     * 索引规则：bit0 = ±X, bit1 = ±Y, bit2 = ±Z。
     */
    public Vec3[] computeWorldCorners() {
        Vec3[] corners = new Vec3[8];
        for (int i = 0; i < 8; i++) {
            double sx = ((i & 1) == 0 ? -this.hx : this.hx);
            double sy = ((i & 2) == 0 ? -this.hy : this.hy);
            double sz = ((i & 4) == 0 ? -this.hz : this.hz);
            corners[i] = this.localToWorld(new Vec3(sx, sy, sz));
        }
        return corners;
    }

    /**
     * 判断一个实体脚底（AABB）是否稳稳站在本 OBB 的任意朝上表面上，返回距离表面的高度差（<= margin 时有效），
     * 否则返回 Double.NaN。
     */
    public double querySupportSurfaceGap(AABB entityBox, double maxGap) {
        if (!this.broadPhase.inflate(0.25D, maxGap + 0.35D, 0.25D).intersects(entityBox)) {
            return Double.NaN;
        }
        // 取实体脚底正中心投影到本 OBB 局部坐标，同时检验 6 个面的最高朝上承托面
        Vec3 footCenter = new Vec3(
                (entityBox.minX + entityBox.maxX) * 0.5D,
                entityBox.minY,
                (entityBox.minZ + entityBox.maxZ) * 0.5D
        );
        double halfEntR = Math.max(entityBox.getXsize(), entityBox.getZsize()) * 0.42D;
        Vec3 localFoot = this.worldToLocal(footCenter);

        double bestGap = Double.NaN;
        // 检查 OBB 6 个面中所有“法线朝上 (n.y > 0.52)”的可站立表面！
        // 这样无论手臂平举（侧面变顶面）还是大腿平放（正面变顶面），都能精准识别顶面站立！
        bestGap = testFaceSupport(localFoot, this.axisY, this.hy, localFoot.y, Math.abs(localFoot.x), this.hx + halfEntR, Math.abs(localFoot.z), this.hz + halfEntR, maxGap, bestGap);
        bestGap = testFaceSupport(localFoot, this.axisY.scale(-1.0D), this.hy, -localFoot.y, Math.abs(localFoot.x), this.hx + halfEntR, Math.abs(localFoot.z), this.hz + halfEntR, maxGap, bestGap);
        bestGap = testFaceSupport(localFoot, this.axisX, this.hx, localFoot.x, Math.abs(localFoot.y), this.hy + halfEntR, Math.abs(localFoot.z), this.hz + halfEntR, maxGap, bestGap);
        bestGap = testFaceSupport(localFoot, this.axisX.scale(-1.0D), this.hx, -localFoot.x, Math.abs(localFoot.y), this.hy + halfEntR, Math.abs(localFoot.z), this.hz + halfEntR, maxGap, bestGap);
        bestGap = testFaceSupport(localFoot, this.axisZ, this.hz, localFoot.z, Math.abs(localFoot.x), this.hx + halfEntR, Math.abs(localFoot.y), this.hy + halfEntR, maxGap, bestGap);
        bestGap = testFaceSupport(localFoot, this.axisZ.scale(-1.0D), this.hz, -localFoot.z, Math.abs(localFoot.x), this.hx + halfEntR, Math.abs(localFoot.y), this.hy + halfEntR, maxGap, bestGap);

        return bestGap;
    }

    private static double testFaceSupport(Vec3 localFoot, Vec3 faceNormalWorld, double faceHalfExtent,
                                          double signedDistAlongNormal, double uAbs, double uLimit,
                                          double vAbs, double vLimit, double maxGap, double currentBest) {
        if (faceNormalWorld.y < 0.52D) {
            return currentBest;
        }
        if (uAbs > uLimit || vAbs > vLimit) {
            return currentBest;
        }
        double gap = signedDistAlongNormal - faceHalfExtent;
        if (gap >= -0.18D && gap <= maxGap) {
            if (Double.isNaN(currentBest) || Math.abs(gap) < Math.abs(currentBest)) {
                return gap;
            }
        }
        return currentBest;
    }

    /**
     * 查询某世界水平位置 (wx, wz) 在本 OBB 朝上表面上的最高世界 Y 坐标（用于斜坡平滑攀走与贴面吸附）。
     * 先对中心点做零膨胀精确求交（彻底避免水平容差误膨到垂直方向引发站在身上/背上反复弹跳抖动），
     * 仅在中心未命中（脚踩边缘）时回退采样脚印四向边缘点。
     * 若垂直射线未命中本 OBB，返回 Double.NaN。
     */
    public double queryTopSurfaceY(double wx, double wz, double entityMinY, double entityMaxY, double horizontalPad) {
        if (wx < this.broadPhase.minX - horizontalPad || wx > this.broadPhase.maxX + horizontalPad
                || wz < this.broadPhase.minZ - horizontalPad || wz > this.broadPhase.maxZ + horizontalPad) {
            return Double.NaN;
        }
        double centerY = this.raycastTopSurfaceY(wx, wz, entityMinY, entityMaxY);
        if (!Double.isNaN(centerY) || horizontalPad <= 1.0E-5D) {
            return centerY;
        }

        double bestY = Double.NaN;
        double[][] offsets = {
                {horizontalPad, 0.0D}, {-horizontalPad, 0.0D},
                {0.0D, horizontalPad}, {0.0D, -horizontalPad}
        };
        for (double[] off : offsets) {
            double y = this.raycastTopSurfaceY(wx + off[0], wz + off[1], entityMinY, entityMaxY);
            if (!Double.isNaN(y) && (Double.isNaN(bestY) || y > bestY)) {
                bestY = y;
            }
        }
        return bestY;
    }

    private double raycastTopSurfaceY(double wx, double wz, double entityMinY, double entityMaxY) {
        // 在本 OBB 局部空间对竖直射线 P(t) = (wx, t, wz) 做严格零膨胀 Slab 求交！
        double dx0 = wx - this.center.x;
        double dz0 = wz - this.center.z;

        double ox = dx0 * this.axisX.x - this.center.y * this.axisX.y + dz0 * this.axisX.z;
        double oy = dx0 * this.axisY.x - this.center.y * this.axisY.y + dz0 * this.axisY.z;
        double oz = dx0 * this.axisZ.x - this.center.y * this.axisZ.y + dz0 * this.axisZ.z;

        double tMin = -1.0E9D;
        double tMax = 1.0E9D;

        double[] o = {ox, oy, oz};
        double[] d = {this.axisX.y, this.axisY.y, this.axisZ.y};
        double[] h = {this.hx, this.hy, this.hz};

        for (int i = 0; i < 3; i++) {
            if (Math.abs(d[i]) < 1.0E-7D) {
                if (o[i] < -h[i] || o[i] > h[i]) {
                    return Double.NaN;
                }
            } else {
                double inv = 1.0D / d[i];
                double t1 = (-h[i] - o[i]) * inv;
                double t2 = (h[i] - o[i]) * inv;
                if (t1 > t2) {
                    double tmp = t1;
                    t1 = t2;
                    t2 = tmp;
                }
                tMin = Math.max(tMin, t1);
                tMax = Math.min(tMax, t2);
                if (tMin > tMax) {
                    return Double.NaN;
                }
            }
        }
        // tMax 是竖直方向穿透本 OBB 的真实最高顶面 Y！仅当在实体合理高度附近时返回
        if (tMax >= entityMinY - 1.2D && tMax <= entityMaxY + 0.85D) {
            return tMax;
        }
        return Double.NaN;
    }

    /**
     * 标准 15 轴分离轴定理（SAT）：计算世界轴对齐包围盒 {@code aabb} 与本旋转 OBB 的最小分离穿透向量。
     * 未发生相交返回 {@code null}。
     */
    @Nullable
    public SatContact intersectAABB(AABB aabb) {
        if (!this.broadPhase.intersects(aabb)) {
            return null;
        }

        double aCx = (aabb.minX + aabb.maxX) * 0.5D;
        double aCy = (aabb.minY + aabb.maxY) * 0.5D;
        double aCz = (aabb.minZ + aabb.maxZ) * 0.5D;
        double aHx = (aabb.maxX - aabb.minX) * 0.5D;
        double aHy = (aabb.maxY - aabb.minY) * 0.5D;
        double aHz = (aabb.maxZ - aabb.minZ) * 0.5D;

        // 中心差向量（从 OBB 指向 AABB）
        double tx = aCx - this.center.x;
        double ty = aCy - this.center.y;
        double tz = aCz - this.center.z;

        double bestDepth = Double.MAX_VALUE;
        double bestNx = 0.0D;
        double bestNy = 1.0D;
        double bestNz = 0.0D;

        // 15 条候选分离轴：
        // 0..2: 世界三轴 (X, Y, Z)
        // 3..5: OBB 局部三轴 (axisX, axisY, axisZ)
        // 6..14: 世界轴 × OBB 轴 叉积
        double[] ax = {
                1, 0, 0,
                this.axisX.x, this.axisY.x, this.axisZ.x,
                0, 0, 0,
                this.axisX.z, this.axisY.z, this.axisZ.z,
                -this.axisX.y, -this.axisY.y, -this.axisZ.y
        };
        double[] ay = {
                0, 1, 0,
                this.axisX.y, this.axisY.y, this.axisZ.y,
                -this.axisX.z, -this.axisY.z, -this.axisZ.z,
                0, 0, 0,
                this.axisX.x, this.axisY.x, this.axisZ.x
        };
        double[] az = {
                0, 0, 1,
                this.axisX.z, this.axisY.z, this.axisZ.z,
                this.axisX.y, this.axisY.y, this.axisZ.y,
                -this.axisX.x, -this.axisY.x, -this.axisZ.x,
                0, 0, 0
        };

        for (int i = 0; i < 15; i++) {
            double nx = ax[i];
            double ny = ay[i];
            double nz = az[i];
            double lenSq = nx * nx + ny * ny + nz * nz;
            if (lenSq < 1.0E-8D) {
                continue;
            }
            double invLen = 1.0D / Math.sqrt(lenSq);
            nx *= invLen;
            ny *= invLen;
            nz *= invLen;

            double projT = tx * nx + ty * ny + tz * nz;
            double rAabb = aHx * Math.abs(nx) + aHy * Math.abs(ny) + aHz * Math.abs(nz);
            double rObb = this.hx * Math.abs(nx * this.axisX.x + ny * this.axisX.y + nz * this.axisX.z)
                    + this.hy * Math.abs(nx * this.axisY.x + ny * this.axisY.y + nz * this.axisY.z)
                    + this.hz * Math.abs(nx * this.axisZ.x + ny * this.axisZ.y + nz * this.axisZ.z);

            double overlap = (rAabb + rObb) - Math.abs(projT);
            if (overlap <= 1.0E-6D) {
                return null; // 找到分离轴，无相交
            }

            // 轻微偏向主面轴（前 6 轴），减少在边角处因叉积轴浮值导致的微抖
            double weightedOverlap = (i >= 6) ? (overlap * 1.03D) : overlap;
            if (weightedOverlap < bestDepth) {
                bestDepth = weightedOverlap;
                double sign = projT >= 0.0D ? 1.0D : -1.0D;
                bestNx = nx * sign;
                bestNy = ny * sign;
                bestNz = nz * sign;
            }
        }

        // 重新还原精确无加权穿透深度
        double exactProjT = Math.abs(tx * bestNx + ty * bestNy + tz * bestNz);
        double exactAabb = aHx * Math.abs(bestNx) + aHy * Math.abs(bestNy) + aHz * Math.abs(bestNz);
        double exactObb = this.hx * Math.abs(bestNx * this.axisX.x + bestNy * this.axisX.y + bestNz * this.axisX.z)
                + this.hy * Math.abs(bestNx * this.axisY.x + bestNy * this.axisY.y + bestNz * this.axisY.z)
                + this.hz * Math.abs(bestNx * this.axisZ.x + bestNy * this.axisZ.y + bestNz * this.axisZ.z);
        double exactDepth = Math.max(0.0D, (exactAabb + exactObb) - exactProjT);

        Vec3 normal = new Vec3(bestNx, bestNy, bestNz);
        return new SatContact(normal, exactDepth, normal.y > 0.52D);
    }

    /**
     * 精确 3D 射线与本旋转 OBB 求交（Kay-Kajiya 局部空间 Slab 算法）：
     * 供箭矢、投掷物、准星瞄准、近战挥拳与右键交互 100% 对齐旋转刚体表面。
     *
     * @param start   射线起点（世界坐标）
     * @param end     射线终点（世界坐标）
     * @param inflate 表面外扩容差（如箭矢 0.3F、实体 pickRadius）
     * @return 世界空间最近命中点；未命中返回 {@code null}
     */
    @Nullable
    public Vec3 clipRay(Vec3 start, Vec3 end, double inflate) {
        double pad = Math.max(0.0D, inflate);
        Vec3 dir = end.subtract(start);
        Vec3 o = this.worldToLocal(start);

        double hxPad = this.hx + pad;
        double hyPad = this.hy + pad;
        double hzPad = this.hz + pad;

        // 若射线起点已在 OBB 内部，与原版 AABB.contains 保持一致直接命中起点
        if (Math.abs(o.x) <= hxPad && Math.abs(o.y) <= hyPad && Math.abs(o.z) <= hzPad) {
            return start;
        }

        double dx = dir.x * this.axisX.x + dir.y * this.axisX.y + dir.z * this.axisX.z;
        double dy = dir.x * this.axisY.x + dir.y * this.axisY.y + dir.z * this.axisY.z;
        double dz = dir.x * this.axisZ.x + dir.y * this.axisZ.y + dir.z * this.axisZ.z;

        double tMin = 0.0D;
        double tMax = 1.0D;

        double[] orig = {o.x, o.y, o.z};
        double[] d = {dx, dy, dz};
        double[] h = {hxPad, hyPad, hzPad};

        for (int i = 0; i < 3; i++) {
            if (Math.abs(d[i]) < 1.0E-9D) {
                if (orig[i] < -h[i] || orig[i] > h[i]) {
                    return null;
                }
            } else {
                double inv = 1.0D / d[i];
                double t1 = (-h[i] - orig[i]) * inv;
                double t2 = (h[i] - orig[i]) * inv;
                if (t1 > t2) {
                    double tmp = t1;
                    t1 = t2;
                    t2 = tmp;
                }
                tMin = Math.max(tMin, t1);
                tMax = Math.min(tMax, t2);
                if (tMin > tMax) {
                    return null;
                }
            }
        }

        return start.add(dir.scale(tMin));
    }

    /**
     * 计算世界空间任意点到本旋转 OBB 表面的最短距离平方（点在 OBB 内部时返回 0.0）。
     * 用于服务端交互/近战距离精确校验（绕开原版细柱主 AABB 导致的远端肢体点击失效）。
     */
    public double distanceToSqr(Vec3 point) {
        Vec3 local = this.worldToLocal(point);
        double dx = Math.max(0.0D, Math.abs(local.x) - this.hx);
        double dy = Math.max(0.0D, Math.abs(local.y) - this.hy);
        double dz = Math.max(0.0D, Math.abs(local.z) - this.hz);
        return dx * dx + dy * dy + dz * dz;
    }

    /**
     * 计算世界空间任意点到本旋转 OBB 表面的最近点、外法线与距离（超出 {@code maxDistance} 快速返回 null）。
     */
    @Nullable
    public SurfaceContact queryClosestSurface(Vec3 point, double maxDistance) {
        if (!this.broadPhase.inflate(maxDistance + 0.15D).contains(point)) {
            return null;
        }
        Vec3 local = this.worldToLocal(point);
        double cx = Mth.clamp(local.x, -this.hx, this.hx);
        double cy = Mth.clamp(local.y, -this.hy, this.hy);
        double cz = Mth.clamp(local.z, -this.hz, this.hz);

        double ox = local.x - cx;
        double oy = local.y - cy;
        double oz = local.z - cz;
        double distSq = ox * ox + oy * oy + oz * oz;
        if (distSq > maxDistance * maxDistance) {
            return null;
        }

        Vec3 localNormal;
        double dist;
        if (distSq > 1.0E-8D) {
            dist = Math.sqrt(distSq);
            localNormal = new Vec3(ox / dist, oy / dist, oz / dist);
        } else {
            // 点已略微进入 OBB 内部：投影到最近的 6 个面之一并取该面外法线
            dist = 0.0D;
            double penX = this.hx - Math.abs(local.x);
            double penY = this.hy - Math.abs(local.y);
            double penZ = this.hz - Math.abs(local.z);
            if (penX <= penY && penX <= penZ) {
                double s = local.x >= 0.0D ? 1.0D : -1.0D;
                cx = s * this.hx;
                localNormal = new Vec3(s, 0.0D, 0.0D);
            } else if (penY <= penZ) {
                double s = local.y >= 0.0D ? 1.0D : -1.0D;
                cy = s * this.hy;
                localNormal = new Vec3(0.0D, s, 0.0D);
            } else {
                double s = local.z >= 0.0D ? 1.0D : -1.0D;
                cz = s * this.hz;
                localNormal = new Vec3(0.0D, 0.0D, s);
            }
        }

        Vec3 surfaceWorld = this.localToWorld(new Vec3(cx, cy, cz));
        Vec3 normalWorld = new Vec3(
                this.axisX.x * localNormal.x + this.axisY.x * localNormal.y + this.axisZ.x * localNormal.z,
                this.axisX.y * localNormal.x + this.axisY.y * localNormal.y + this.axisZ.y * localNormal.z,
                this.axisX.z * localNormal.x + this.axisY.z * localNormal.y + this.axisZ.z * localNormal.z
        ).normalize();
        return new SurfaceContact(surfaceWorld, normalWorld, dist);
    }

    /**
     * 辅助旋转：将局部方向向量按实体朝向 yawDeg 变换到世界方向（匹配 GiantessKinematics.modelPxToWorldAtYaw）。
     */
    public static Vec3 modelDirToWorld(float bodyYawDeg, Vec3 localDir) {
        float rad = bodyYawDeg * Mth.DEG_TO_RAD;
        double cos = Mth.cos(rad);
        double sin = Mth.sin(rad);
        return new Vec3(
                localDir.x * cos + localDir.z * sin,
                localDir.y,
                localDir.x * sin - localDir.z * cos
        ).normalize();
    }
}
