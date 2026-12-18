package com.example.raglab;
import com.example.raglab.Knowledge.SearchHit;
import java.util.List;
/** Both modes search the same children; only context expansion changes. */
public interface ChildSearch {
    List<SearchHit> search(String query, int topK);
    String method();
}
