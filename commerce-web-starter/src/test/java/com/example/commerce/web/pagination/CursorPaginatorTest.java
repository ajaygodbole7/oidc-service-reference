package com.example.commerce.web.pagination;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import org.junit.jupiter.api.Test;

class CursorPaginatorTest {

  private final CursorPaginator paginator = new CursorPaginator(20, 100);

  @Test
  void encodeDecode_roundTrips() {
    String id = "0GZ8YQ1234567";
    String cursor = CursorPaginator.encodeCursor(id);
    assertThat(cursor).isNotNull().isNotEqualTo(id); // opaque, not the raw id
    assertThat(CursorPaginator.decodeCursor(cursor)).isEqualTo(id);
  }

  @Test
  void encode_isSymmetricWithDecode_forEveryCursorSafeId() {
    // encode/decode must round-trip for every id the system mints. A non-cursor-safe id is an
    // id-scheme bug (not user input): encode fails loud rather than emitting a nextCursor that
    // decodeCursor would silently reject, which would strand the client on page 1.
    assertThatThrownBy(() -> CursorPaginator.encodeCursor("id with spaces"))
        .isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() -> CursorPaginator.encodeCursor("a".repeat(65)))
        .isInstanceOf(IllegalStateException.class);
    // A safe id encodes to a cursor decode accepts (the round-trip contract holds).
    String cursor = CursorPaginator.encodeCursor("6801HWW000000");
    assertThat(CursorPaginator.decodeCursor(cursor)).isEqualTo("6801HWW000000");
  }

  @Test
  void decode_blankOrMalformedIsFirstPage() {
    assertThat(CursorPaginator.decodeCursor(null)).isNull();
    assertThat(CursorPaginator.decodeCursor("")).isNull();
    assertThat(CursorPaginator.decodeCursor("   ")).isNull();
    assertThat(CursorPaginator.decodeCursor("!!!not base64!!!")).isNull();
  }

  @Test
  void decode_rejectsHostileDecodedPayloads() {
    // A cursor is a keyset boundary id one hop from a WHERE id > :cursor bind. Valid base64 whose
    // decoded bytes are not a plausible id — control chars, non-ASCII, over-long, or printable
    // punctuation like a SQL fragment — decodes to null (first page) rather than flowing on as an
    // arbitrary-bytes carrier.
    String controlChars = encode("id\n; DROP TABLE orders");
    String nonAscii = encode("idé");
    String overLong = encode("a".repeat(65));
    String sqlFragment = encode("' OR 1=1--"); // printable ASCII, no control chars, still not an id

    assertThat(CursorPaginator.decodeCursor(controlChars)).isNull();
    assertThat(CursorPaginator.decodeCursor(nonAscii)).isNull();
    assertThat(CursorPaginator.decodeCursor(overLong)).isNull();
    assertThat(CursorPaginator.decodeCursor(sqlFragment)).isNull();
  }

  private static String encode(String raw) {
    return Base64.getUrlEncoder().withoutPadding().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
  }

  @Test
  void resolveLimit_defaultsAndCaps() {
    assertThat(paginator.resolveLimit(null)).isEqualTo(20); // default
    assertThat(paginator.resolveLimit(0)).isEqualTo(20); // non-positive -> default
    assertThat(paginator.resolveLimit(-5)).isEqualTo(20);
    assertThat(paginator.resolveLimit(10)).isEqualTo(10); // within range
    assertThat(paginator.resolveLimit(5_000)).isEqualTo(100); // clamped to max, not rejected
  }

  @Test
  void paginate_overFetchYieldsNextCursor() {
    // limit 2, repository fetched limit+1 = 3 rows.
    List<String> fetched = List.of("AAA", "BBB", "CCC");
    Page<String> page = CursorPaginator.paginate(fetched, 2, id -> id);

    assertThat(page.items()).containsExactly("AAA", "BBB"); // surplus row dropped
    assertThat(page.hasNext()).isTrue();
    assertThat(page.nextCursor()).isEqualTo(CursorPaginator.encodeCursor("BBB")); // last kept row's id
    assertThat(CursorPaginator.decodeCursor(page.nextCursor())).isEqualTo("BBB");
  }

  @Test
  void paginate_lastPageHasNoCursor() {
    List<String> fetched = List.of("AAA", "BBB"); // exactly limit, no surplus
    Page<String> page = CursorPaginator.paginate(fetched, 2, id -> id);

    assertThat(page.items()).containsExactly("AAA", "BBB");
    assertThat(page.hasNext()).isFalse();
    assertThat(page.nextCursor()).isNull();
  }
}
