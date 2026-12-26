package com.fivebros.backend.fleet;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

import org.apache.poi.ooxml.POIXMLException;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DateUtil;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.multipart.MultipartFile;

import com.fivebros.backend.common.error.ApiException;

record BatterySohImportFile(
        String reference, List<BatterySohImportFile.Row> rows, byte[] content, BatterySohImportFile.Format format) {
    static final String HEADER = "serial,soh_percent,measured_on";
    private static final int MAX_ROWS = 2000;
    private static final long MAX_BYTES = 1024 * 1024;
    private static final String CSV_CELL = "(\"(?:[^\"]|\"\")*+\"|[^,\"]*)";
    private static final Pattern CSV_ROW = Pattern.compile(CSV_CELL + "," + CSV_CELL + "," + CSV_CELL);

    enum Format {
        CSV(".csv", new MediaType("text", "csv")),
        XLSX(".xlsx", new MediaType("application", "vnd.openxmlformats-officedocument.spreadsheetml.sheet"));

        final String extension;
        final MediaType mediaType;

        Format(String extension, MediaType mediaType) {
            this.extension = extension;
            this.mediaType = mediaType;
        }
    }

    record Row(int number, String serial, String percent, String measuredOn, String error) {}

    static BatterySohImportFile parse(MultipartFile upload) {
        if (upload.isEmpty() || upload.getSize() > MAX_BYTES) {
            throw invalid("SOH_IMPORT_FILE_SIZE", "Upload a non-empty file up to 1 MiB");
        }
        String name = upload.getOriginalFilename();
        String lower = name == null ? "" : name.toLowerCase(Locale.ROOT);
        try {
            byte[] data = upload.getBytes();
            List<Row> rows;
            Format format;
            if (lower.endsWith(Format.CSV.extension)) {
                format = Format.CSV;
                rows = csv(data);
            } else if (lower.endsWith(Format.XLSX.extension)) {
                format = Format.XLSX;
                rows = excel(data);
            } else {
                throw invalid("SOH_IMPORT_FILE_TYPE", "Use a CSV or XLSX file");
            }
            if (rows.isEmpty()) throw invalid("SOH_IMPORT_EMPTY", "The file must contain at least one data row");
            return new BatterySohImportFile(reference(data), List.copyOf(rows), data, format);
        } catch (IOException | POIXMLException | IllegalArgumentException e) {
            throw invalid("SOH_IMPORT_INVALID_FILE", "The CSV or XLSX file could not be read");
        }
    }

    private static List<Row> csv(byte[] data) throws IOException {
        String content = StandardCharsets.UTF_8
                .newDecoder()
                .decode(ByteBuffer.wrap(data))
                .toString();
        String[] lines = content.replaceFirst("^\uFEFF", "").split("\\R", -1);
        var header = CSV_ROW.matcher(lines[0]);
        if (!header.matches()) throw invalidHeader();
        validateHeader(unquote(header.group(1)), unquote(header.group(2)), unquote(header.group(3)));
        var rows = new ArrayList<Row>();
        for (int i = 1; i < lines.length; i++) {
            if (lines[i].isBlank()) continue;
            // A valid data row has exactly three fields. Embedded line breaks are not valid field values.
            var line = lines[i].length() <= 1024 ? CSV_ROW.matcher(lines[i]) : null;
            add(
                    rows,
                    line != null && line.matches()
                            ? new Row(
                                    i + 1, unquote(line.group(1)), unquote(line.group(2)), unquote(line.group(3)), null)
                            : invalidRow(i + 1, "SOH_IMPORT_COLUMNS"));
        }
        return rows;
    }

    private static List<Row> excel(byte[] data) throws IOException {
        try (var workbook = new XSSFWorkbook(new ByteArrayInputStream(data))) {
            if (workbook.getNumberOfSheets() != 1) {
                throw invalid("SOH_IMPORT_SHEET_COUNT", "The workbook must contain one worksheet");
            }
            var sheet = workbook.getSheetAt(0);
            var header = sheet.getRow(0);
            if (header == null || header.getLastCellNum() != 3) throw invalidHeader();
            validateHeader(value(header.getCell(0), 0), value(header.getCell(1), 1), value(header.getCell(2), 2));
            var rows = new ArrayList<Row>();
            for (var row : sheet) {
                if (row.getRowNum() == 0 || row.getPhysicalNumberOfCells() == 0) continue;
                int number = row.getRowNum() + 1;
                if (row.getLastCellNum() > 3) {
                    boolean extra = false;
                    for (Cell cell : row) {
                        if (cell.getColumnIndex() >= 3 && cell.getCellType() != CellType.BLANK) extra = true;
                    }
                    if (extra) {
                        add(rows, invalidRow(number, "SOH_IMPORT_COLUMNS"));
                        continue;
                    }
                }
                try {
                    String serial = value(row.getCell(0), 0);
                    String percent = value(row.getCell(1), 1);
                    String date = value(row.getCell(2), 2);
                    if (!serial.isBlank() || !percent.isBlank() || !date.isBlank()) {
                        add(rows, new Row(number, serial, percent, date, null));
                    }
                } catch (IllegalArgumentException e) {
                    add(rows, invalidRow(number, "SOH_IMPORT_CELL_TYPE"));
                }
            }
            return rows;
        }
    }

    private static String value(Cell cell, int column) {
        if (cell == null || cell.getCellType() == CellType.BLANK) return "";
        if (cell.getCellType() == CellType.STRING) return cell.getStringCellValue();
        if (cell.getCellType() != CellType.NUMERIC) throw new IllegalArgumentException("Unsupported cell type");
        if (column == 2 && DateUtil.isCellDateFormatted(cell)) {
            return cell.getLocalDateTimeCellValue().toLocalDate().toString();
        }
        BigDecimal number = BigDecimal.valueOf(cell.getNumericCellValue());
        String format = cell.getCellStyle().getDataFormatString();
        if (column == 1 && format != null && format.contains("%")) {
            number = number.movePointRight(2);
        }
        return number.stripTrailingZeros().toPlainString();
    }

    private static void validateHeader(String serial, String percent, String date) {
        if (!List.of("serial", "serialnumber", "mapin").contains(normalize(serial))
                || !List.of("soh", "sohpercent", "sohpct").contains(normalize(percent))
                || !List.of("measuredon", "measureddate", "ngaydo").contains(normalize(date))) {
            throw invalidHeader();
        }
    }

    private static String normalize(String name) {
        return Normalizer.normalize(name.toLowerCase(Locale.ROOT).replace('đ', 'd'), Normalizer.Form.NFD)
                .replaceAll("[^a-z0-9]", "");
    }

    private static String unquote(String value) {
        return value.startsWith("\"") ? value.substring(1, value.length() - 1).replace("\"\"", "\"") : value;
    }

    private static Row invalidRow(int row, String code) {
        return new Row(row, "", "", "", code);
    }

    private static void add(List<Row> rows, Row row) {
        if (rows.size() >= MAX_ROWS) throw invalid("SOH_IMPORT_TOO_MANY_ROWS", "Use at most 2000 data rows");
        rows.add(row);
    }

    private static String reference(byte[] data) {
        try {
            return "sha256:"
                    + HexFormat.of()
                            .formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is unavailable", e);
        }
    }

    private static ApiException invalidHeader() {
        return invalid("SOH_IMPORT_HEADER", "Expected columns serial, soh_percent and measured_on");
    }

    private static ApiException invalid(String code, String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, code, message);
    }
}
