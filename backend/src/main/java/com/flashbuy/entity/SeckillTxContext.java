package com.flashbuy.entity;

import lombok.Getter;
import lombok.Setter;
import org.springframework.transaction.support.TransactionSynchronization;

@Getter
@Setter
public class SeckillTxContext {

    private int completionStatus =
            TransactionSynchronization.STATUS_UNKNOWN;
}