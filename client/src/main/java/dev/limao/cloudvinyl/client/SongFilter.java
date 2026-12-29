package dev.limao.cloudvinyl.client;

import dev.limao.cloudvinyl.music.Music.Access;
import dev.limao.cloudvinyl.music.Music.Entry;
import dev.limao.cloudvinyl.music.Music.Source;

import java.util.ArrayList;
import java.util.List;

/** A local projection of one loaded page. Neither playback grants nor detail
 * requests are part of filtering. The server still authorizes every burn. */
enum SongFilter {
    OFF("不过滤"), PREVIEW("可试听"), RECORD("可刻录");

    final String label;
    SongFilter(String label) { this.label=label; }

    boolean accepts(Access access,boolean keepUnknown) {
        if (this==OFF) return true;
        return switch (access) {
            case FULL -> true;
            case PREVIEW -> this==PREVIEW;
            case NONE -> false;
            case UNKNOWN -> keepUnknown;
        };
    }

    List<Entry> apply(List<Entry> rows,boolean keepUnknown,Source source) {
        if (this==OFF || rows.isEmpty()) return rows;
        var out=new ArrayList<Entry>(rows.size());
        for (var row:rows) {
            var shown=row;
            if (row.access()==Access.UNKNOWN) {
                var known=source.cachedDetail(row.track().id());
                if (known!=null && known.track().id()==row.track().id() && known.access()!=Access.UNKNOWN) {
                    shown=new Entry(row.track(), row.cover().isBlank()?known.cover():row.cover(),known.access());
                }
            }
            if (accepts(shown.access(),keepUnknown)) out.add(shown);
        }
        return List.copyOf(out);
    }
}
