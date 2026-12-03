package io.github.truscdo.mixauth.login;

import com.mojang.authlib.GameProfile;
import io.github.truscdo.mixauth.compat.ProfileCompat;

import java.util.Objects;
import java.util.UUID;

/**
 * 单次登录请求经过合法性校验后的不可变身份快照，避免异步回调读取可变连接字段产生串扰。
 */
public record LoginRequestIdentity(
        String username,
        UUID requestedProfileId,
        GameProfile canonicalOfflineProfile,
        UUID canonicalOfflineUuid) {

    public LoginRequestIdentity {
        Objects.requireNonNull(username, "username");
        Objects.requireNonNull(requestedProfileId, "requestedProfileId");
        Objects.requireNonNull(canonicalOfflineProfile, "canonicalOfflineProfile");
        Objects.requireNonNull(canonicalOfflineUuid, "canonicalOfflineUuid");
    }

    public static LoginRequestIdentity create(
            String username,
            UUID requestedProfileId,
            GameProfile canonicalOfflineProfile) {
        UUID canonicalOfflineUuid = ProfileCompat.uuid(canonicalOfflineProfile);
        if (canonicalOfflineUuid == null) {
            throw new IllegalArgumentException("Canonical offline profile has no UUID");
        }
        return new LoginRequestIdentity(
                username,
                requestedProfileId,
                canonicalOfflineProfile,
                canonicalOfflineUuid);
    }
}
