package com.hsmibot.mapping.service;

/** Published in the transaction that changes a House's map or zone layout. */
public record MapLayoutChanged(Long houseId) {}
