package io.github.truscdo.mixauth.validation;

import io.github.truscdo.mixauth.AuthLogger;
import io.github.truscdo.mixauth.LogUtil;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

/**
 * 离线模式 UUID 检测器。
 *
 * <p>
 * 根据客户端提供的用户名和 UUID，判断该 UUID 是否属于离线模式。
 * 检测算法覆盖以下场景：
 * </p>
 *
 * <ul>
 * <li><b>标准离线 UUID</b> — 使用
 * {@code UUID.nameUUIDFromBytes("OfflinePlayer:" + username)} 重算对比（确定性）</li>
 * <li><b>PCL 专有离线 UUID</b> — 位特征校验 + 用户名字长验证（1～16 字符）</li>
 * <li><b>Nil 离线占位 UUID</b> — 全零 UUID（{@code 00000000-0000-0000-0000-000000000000}），覆盖 PojavLauncher 等客户端占位标识</li>
 * <li><b>未知类型</b> — 非标准离线 / 非 PCL / 非 Nil，需进一步查验</li>
 * </ul>
 *
 * <p>
 * 返回两种定性结果：
 * </p>
 * <ul>
 * <li>{@link DetectionResult#CONFIRMED CONFIRMED}（确认）— 确定性判为离线模式 UUID</li>
 * <li>{@link DetectionResult#NEEDS_VERIFICATION NEEDS_VERIFICATION}（待查验）—
 * 无法本地确认，需走 API 或其他途径进一步验证</li>
 * </ul>
 */
public final class OfflineModeDetector {
    private static final AuthLogger LOGGER = LogUtil.getLogger(OfflineModeDetector.class);

    private static final long PCL_MSB_MASK = 0xFFFF_FFFF_FFFF_F000L;
    private static final long PCL_MSB_EXPECTED = 0x0000_0000_0000_3000L;
    private static final long PCL_LENGTH_MASK = 0x0FFFL;
    private static final long PCL_LSB_VARIANT = 0x9L;
    private static final int MIN_USERNAME_LENGTH = 1;
    private static final int MAX_USERNAME_LENGTH = 16;

    private OfflineModeDetector() {
    }

    /**
     * 检测定性结果。
     */
    public enum DetectionResult {
        /**
         * 确认是离线模式 UUID（本地确定性判断）。
         */
        CONFIRMED,
        /**
         * 无法本地确认，需要进一步查验（如查询 Mojang API）。
         */
        NEEDS_VERIFICATION
    }

    /**
     * UUID 类型详细分类。
     */
    public enum UuidType {
        /** 标准离线 UUID，{@code UUID.nameUUIDFromBytes("OfflinePlayer:" + username)} 匹配 */
        STANDARD_OFFLINE,
        /** PCL 专有离线 UUID（结构特征 + 用户名字长匹配） */
        PCL_OFFLINE,
        /** 全零 Nil 离线占位 UUID（如 PojavLauncher 等客户端使用的 {@code 00000000-0000-0000-0000-000000000000}） */
        NIL_OFFLINE,

        /** 无法识别的 UUID 类型（非标准离线、非 PCL、非 Nil） */
        UNKNOWN
    }

    /**
     * 检测结果详情。
     *
     * @param result 定性结果（确认 / 待查验）
     * @param type   UUID 类型详细分类
     */
    public record CheckResult(
            DetectionResult result,
            UuidType type) {
        /**
         * 快速判断此结果是否为"确认"。
         *
         * @return 当且仅当 {@code result == CONFIRMED}
         */
        public boolean isConfirmed() {
            return result == DetectionResult.CONFIRMED;
        }

        /**
         * 快速判断此结果是否为"待查验"。
         *
         * @return 当且仅当 {@code result == NEEDS_VERIFICATION}
         */
        public boolean needsVerification() {
            return result == DetectionResult.NEEDS_VERIFICATION;
        }
    }

    /**
     * 检测给定的用户名和 UUID 是否为离线模式。
     *
     * @param username 客户端提供的用户名
     * @param uuid     客户端提供的 UUID
     * @return 检测结果（{@link CheckResult}），包含定性结论和详细分类
     */
    public static CheckResult check(String username, UUID uuid) {
        // 参数基本校验
        if (username == null || username.isBlank() || uuid == null) {
            return new CheckResult(
                    DetectionResult.NEEDS_VERIFICATION,
                    UuidType.UNKNOWN);
        }

        // 1. 方案一：重算标准离线 UUID 对比 ★ 确定性
        CheckResult standardResult = checkStandardOffline(username, uuid);
        if (standardResult != null) {
            return standardResult;
        }

        // 2. 方案二：PCL 专有 UUID 检测
        CheckResult pclResult = checkPclOffline(username, uuid);
        if (pclResult != null) {
            return pclResult;
        }

        // 3. 方案三：全零 Nil 占位 UUID 检测（如 PojavLauncher）
        CheckResult nilResult = checkNilOffline(uuid);
        if (nilResult != null) {
            return nilResult;
        }

        // 4. 兜底：未通过以上检测，需要进一步查验
        return new CheckResult(
                DetectionResult.NEEDS_VERIFICATION,
                UuidType.UNKNOWN);
    }

    // ========== 内部检测方法 ==========

    /**
     * 标准离线 UUID 检测：重算 {@code UUID.nameUUIDFromBytes("OfflinePlayer:" + username)}
     * 并比对。
     *
     * @return 如果匹配则返回 CONFIRMED + STANDARD_OFFLINE，否则返回 {@code null}
     */
    private static CheckResult checkStandardOffline(String username, UUID uuid) {
        UUID expected = UUID.nameUUIDFromBytes(
                ("OfflinePlayer:" + username).getBytes(StandardCharsets.UTF_8));
        if (expected.equals(uuid)) {
            LOGGER.debug("Standard offline UUID confirmed for user '{}'", username);
            return new CheckResult(
                    DetectionResult.CONFIRMED,
                    UuidType.STANDARD_OFFLINE);
        }
        return null;
    }

    /**
     * PCL 专有离线 UUID 检测：基于高低 64 位掩码的结构特征 + 用户名字长验证。
     *
     * <p>
     * PCL UUID 位布局（32 位十六进制字符）：
     * </p>
     *
     * <pre>
     *   msb (bits 63..0) = 0000_0000_0000 (前 12 位 hex 全 0) | 3 (第 13 位版本 hex) | length (低 12 位长度 hex: 001..010)
     *   lsb (bits 63..0) = 9 (第 17 位固定变体 hex) | hash (低 60 位哈希 hex，含 PCL2 皮肤调制末尾 5 位)
     * </pre>
     *
     * @return 如果结构匹配且用户名字长一致，返回 CONFIRMED + PCL_OFFLINE；否则 {@code null}
     */
    private static CheckResult checkPclOffline(String username, UUID uuid) {
        long msb = uuid.getMostSignificantBits();
        long lsb = uuid.getLeastSignificantBits();

        // 特征 1 & 2：前 12 位 hex 全 0、版本位（第 13 位 hex）为 3、变体位（第 17 位 hex）为 9
        if ((msb & PCL_MSB_MASK) != PCL_MSB_EXPECTED || (lsb >>> 60) != PCL_LSB_VARIANT) {
            return null;
        }

        // 特征 3：提取低 12 位作为用户名长度（原版与项目支持 1 ~ 16 字符）
        int reconstructedLength = (int) (msb & PCL_LENGTH_MASK);
        if (reconstructedLength < MIN_USERNAME_LENGTH || reconstructedLength > MAX_USERNAME_LENGTH) {
            return null;
        }

        // 长度不匹配时返回 null，不短路后续检测规则
        if (reconstructedLength != username.length()) {
            LOGGER.debug("UUID structure resembles PCL but length mismatch: expected={}, actual={}",
                    reconstructedLength, username.length());
            return null;
        }

        LOGGER.debug("PCL offline UUID confirmed for user '{}' (length={})", username, reconstructedLength);
        return new CheckResult(
                DetectionResult.CONFIRMED,
                UuidType.PCL_OFFLINE);
    }

    /**
     * Nil 离线占位 UUID 检测：全零 UUID（{@code 00000000-0000-0000-0000-000000000000}）。
     *
     * @return 如果是全零 UUID 则返回 CONFIRMED + NIL_OFFLINE，否则返回 {@code null}
     */
    private static CheckResult checkNilOffline(UUID uuid) {
        if (uuid.getMostSignificantBits() == 0L && uuid.getLeastSignificantBits() == 0L) {
            LOGGER.debug("Nil offline UUID confirmed");
            return new CheckResult(
                    DetectionResult.CONFIRMED,
                    UuidType.NIL_OFFLINE);
        }
        return null;
    }
}
