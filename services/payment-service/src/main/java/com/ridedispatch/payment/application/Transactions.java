package com.ridedispatch.payment.application;

import java.util.function.Supplier;

/** Port: run work in one database transaction (keeps the application layer framework-free and testable in memory). */
public interface Transactions {

    <T> T inTransaction(Supplier<T> work);
}
