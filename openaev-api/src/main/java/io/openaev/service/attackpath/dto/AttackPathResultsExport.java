package io.openaev.service.attackpath.dto;

import java.util.stream.Stream;

/**
 * The results export of a simulation: its file name and its rows, in attack order. The rows are
 * read lazily: the caller consumes and closes them inside its transaction.
 */
public record AttackPathResultsExport(String fileName, Stream<AttackPathResultRow> rows) {}
