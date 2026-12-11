package io.openaev.utils;

import static com.opencsv.ICSVWriter.DEFAULT_SEPARATOR;

import com.opencsv.CSVParserBuilder;
import com.opencsv.CSVReader;
import com.opencsv.CSVReaderBuilder;
import com.opencsv.ICSVParser;
import com.opencsv.exceptions.CsvValidationException;
import io.openaev.rest.exception.BadRequestException;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** Reads an uploaded CSV file as the exports of the platform write it. */
public final class CsvImportUtils {

  private static final char BOM = '﻿';

  private CsvImportUtils() {}

  /**
   * The non-blank lines of the file, its header first, without a leading byte order mark.
   *
   * @throws BadRequestException when the file is not UTF-8 or not a valid CSV file, with a fixed
   *     message
   */
  public static List<String[]> readLines(InputStream content) {
    try (CSVReader reader =
        new CSVReaderBuilder(
                new InputStreamReader(
                    content,
                    StandardCharsets.UTF_8
                        .newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT)))
            .withCSVParser(
                new CSVParserBuilder()
                    .withSeparator(DEFAULT_SEPARATOR)
                    // The exports double a quote and have no other escape: a backslash is data.
                    .withEscapeChar(ICSVParser.NULL_CHARACTER)
                    .withIgnoreQuotations(false)
                    .build())
            .build()) {
      List<String[]> lines = new ArrayList<>();
      String[] line;
      while ((line = reader.readNext()) != null) {
        if (line.length > 1 || !line[0].isBlank()) {
          lines.add(line);
        }
      }
      if (!lines.isEmpty() && lines.getFirst()[0].indexOf(BOM) == 0) {
        lines.getFirst()[0] = lines.getFirst()[0].substring(1);
      }
      return lines;
    } catch (CharacterCodingException e) {
      throw new BadRequestException("The file is not encoded in UTF-8");
    } catch (CsvValidationException e) {
      throw new BadRequestException("The file is not a valid CSV file");
    } catch (IOException e) {
      // CsvMalformedLineException (an unbalanced quote) is one of them.
      throw new BadRequestException("The file could not be read as a CSV file");
    }
  }

  /**
   * A free-text cell as it was typed: the formula neutralisation of the export taken back off,
   * trimmed; empty when the cell is absent.
   */
  public static String textCell(String value) {
    return value == null ? "" : CsvInjectionUtils.undoNeutralisation(value).trim();
  }
}
