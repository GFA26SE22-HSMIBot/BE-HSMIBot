package com.hsmibot.account.entity;

/** Account lifecycle only; house permissions belong to HouseMember. */
public enum AccountStatus {
    ACTIVE,
    INACTIVE,
    PENDING_VERIFICATION
}
