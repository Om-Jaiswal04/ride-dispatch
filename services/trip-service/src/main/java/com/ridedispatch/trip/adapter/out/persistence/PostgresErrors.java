package com.ridedispatch.trip.adapter.out.persistence;

import org.jspecify.annotations.Nullable;
import org.postgresql.util.PSQLException;
import org.postgresql.util.ServerErrorMessage;

/** Extracts the violated constraint's name, so each unique index can map to its own error code. */
final class PostgresErrors {

    private PostgresErrors() {
    }

    static @Nullable String constraintName(Throwable error) {
        for (Throwable t = error; t != null; t = t.getCause()) {
            if (t instanceof PSQLException psql) {
                ServerErrorMessage message = psql.getServerErrorMessage();
                return message == null ? null : message.getConstraint();
            }
        }
        return null;
    }
}
