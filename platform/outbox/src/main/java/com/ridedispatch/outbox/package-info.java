/**
 * Transactional outbox shared by the services that publish domain events from a database (ADR-0005). Each service
 * owns an {@code outbox} table with the schema in this package's README.
 */
@NullMarked
package com.ridedispatch.outbox;

import org.jspecify.annotations.NullMarked;
