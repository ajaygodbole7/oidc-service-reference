package com.example.commerce.web.pagination;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;

/**
 * Keyset pagination over fixed-width sortable TSID ids. Usage in a service:
 *
 * <pre>{@code
 * int limit = paginator.resolveLimit(requestedSize);          // clamp to [1, maxPageSize]
 * String afterId = paginator.decodeCursor(requestCursor);     // null => first page
 * List<Row> rows = repo.findKeyset(afterId, limit + 1);       // OVER-fetch by one
 * Page<Row> page = paginator.paginate(rows, limit, Row::id);  // splits off nextCursor
 * }</pre>
 *
 * The cursor is the opaque base64url of the last returned row's id; it carries no offset and no
 * server state. A blank or malformed cursor decodes to null (first page) — never an error.
 */
public final class CursorPaginator {

  // A cursor carries a keyset boundary id, one hop from a WHERE id > :cursor bind. Ids are not all
  // TSIDs — services also key on short business ids — so we cannot pin the strict TSID shape;
  // instead decodeCursor caps length and rejects non-printable-ASCII payloads as hostile.
  private static final int MAX_CURSOR_ID_LENGTH = 64;

  private final int defaultPageSize;
  private final int maxPageSize;

  public CursorPaginator(int defaultPageSize, int maxPageSize) {
    if (defaultPageSize < 1) {
      throw new IllegalArgumentException("defaultPageSize must be >= 1");
    }
    if (maxPageSize < defaultPageSize) {
      throw new IllegalArgumentException("maxPageSize must be >= defaultPageSize");
    }
    this.defaultPageSize = defaultPageSize;
    this.maxPageSize = maxPageSize;
  }

  public int defaultPageSize() {
    return defaultPageSize;
  }

  public int maxPageSize() {
    return maxPageSize;
  }

  /**
   * Clamp a requested page size into {@code [1, maxPageSize]}. A null or non-positive request falls
   * back to {@code defaultPageSize}; an over-large request is clamped down to {@code maxPageSize}
   * (never rejected).
   */
  public int resolveLimit(@Nullable Integer requested) {
    if (requested == null || requested < 1) {
      return defaultPageSize;
    }
    return Math.min(requested, maxPageSize);
  }

  /**
   * base64url(no-padding) of the id; null/blank id yields null. The id MUST satisfy the same
   * cursor-safe contract that {@link #decodeCursor} enforces (identifier charset, length cap), so
   * encode/decode round-trip for every id this system mints (all server-side TSIDs qualify). A
   * non-conforming id is a server-side id-scheme bug, not user input: fail loud here rather than
   * emit a {@code nextCursor} that {@code decodeCursor} would silently reject (stranding the client
   * on page 1).
   */
  public static @Nullable String encodeCursor(@Nullable String id) {
    if (id == null || id.isBlank()) {
      return null;
    }
    if (!isSafeCursorId(id)) {
      throw new IllegalStateException(
          "cursor id is not cursor-safe (expected identifier charset [A-Za-z0-9_:-], length <= "
              + MAX_CURSOR_ID_LENGTH + "); this is an id-scheme bug, not user input");
    }
    return Base64.getUrlEncoder().withoutPadding().encodeToString(id.getBytes(StandardCharsets.UTF_8));
  }

  /**
   * Inverse of {@link #encodeCursor}; a blank, malformed, or hostile cursor decodes to null (first
   * page). "Hostile" is a decoded payload that is over-long or carries non-printable-ASCII bytes —
   * clearly not an id, and unwanted one hop from a keyset bind.
   */
  public static @Nullable String decodeCursor(@Nullable String cursor) {
    if (cursor == null || cursor.isBlank()) {
      return null;
    }
    try {
      String decoded = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
      return isSafeCursorId(decoded) ? decoded : null;
    } catch (IllegalArgumentException malformed) {
      return null;
    }
  }

  // A decoded cursor must look like an id: non-blank, within a sane length cap, and drawn only from
  // the identifier charset [A-Za-z0-9_:-]. This covers TSIDs (Crockford base32) and the short
  // business ids services also key on, while rejecting control chars, non-ASCII bytes, over-long
  // payloads, AND printable punctuation like quotes/spaces/semicolons — so a decoded SQL fragment
  // (e.g. "' OR 1=1--") never survives as a keyset value. Not pinned to the strict TSID shape,
  // which would wrongly drop the valid hyphenated ids some list endpoints use.
  private static boolean isSafeCursorId(String decoded) {
    if (decoded.isBlank() || decoded.length() > MAX_CURSOR_ID_LENGTH) {
      return false;
    }
    for (int i = 0; i < decoded.length(); i++) {
      char c = decoded.charAt(i);
      boolean allowed =
          (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')
              || c == '-' || c == '_' || c == ':';
      if (!allowed) {
        return false;
      }
    }
    return true;
  }

  /**
   * Split an over-fetched list into a page. {@code fetched} must hold up to {@code limit + 1} rows
   * (the repository fetched one extra to detect a next page). When more than {@code limit} rows came
   * back, the surplus is dropped and {@code nextCursor} is the encoded id of the last kept row;
   * otherwise this is the last page and {@code nextCursor} is null.
   *
   * @param idExtractor reads the sortable TSID id from a row
   */
  public static <T> Page<T> paginate(List<T> fetched, int limit, Function<T, String> idExtractor) {
    if (limit < 1) {
      throw new IllegalArgumentException("limit must be >= 1");
    }
    if (fetched.size() <= limit) {
      return new Page<>(fetched, null);
    }
    List<T> items = List.copyOf(fetched.subList(0, limit));
    String nextCursor = encodeCursor(idExtractor.apply(items.get(items.size() - 1)));
    return new Page<>(items, nextCursor);
  }
}
