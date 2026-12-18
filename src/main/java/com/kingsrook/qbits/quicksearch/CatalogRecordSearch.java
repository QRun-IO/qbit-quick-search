/*
 * Copyright 2026 Kingsrook, LLC
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.kingsrook.qbits.quicksearch;


import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.stream.Collectors;
import com.kingsrook.qbits.quicksearch.actions.QuickSearchAction;
import com.kingsrook.qbits.quicksearch.actions.QuickSearchRecordSearchProvider;
import com.kingsrook.qbits.quicksearch.api.QuickSearchSuggest;
import com.kingsrook.qbits.quicksearch.api.QuickSearchSuggestSpec;
import com.kingsrook.qbits.quicksearch.config.QuickSearchFieldRules;
import com.kingsrook.qbits.quicksearch.processes.IndexingUtils;
import com.kingsrook.qqq.backend.core.actions.tables.RecordSearchAction;
import com.kingsrook.qqq.backend.core.actions.tables.RecordSearchProviderInterface;
import com.kingsrook.qqq.backend.core.context.QContext;
import com.kingsrook.qqq.backend.core.exceptions.QException;
import com.kingsrook.qqq.backend.core.model.actions.tables.search.RecordSearchInput;
import com.kingsrook.qqq.backend.core.model.actions.tables.search.RecordSearchOutput;
import com.kingsrook.qqq.backend.core.model.actions.tables.search.RecordSearchResult;
import com.kingsrook.qqq.backend.core.model.actions.tables.search.RecordSearchSource;
import com.kingsrook.qqq.backend.core.model.actions.tables.search.RecordSearchTableSummary;
import com.kingsrook.qqq.backend.core.model.metadata.QInstance;
import com.kingsrook.qqq.backend.core.model.metadata.code.QCodeReference;
import com.kingsrook.qqq.backend.core.model.metadata.tables.QTableMetaData;
import com.kingsrook.qqq.backend.core.model.metadata.QSupplementalInstanceMetaData;
import com.kingsrook.qqq.middleware.javalin.specs.extensions.MiddlewareSpecExtensionsMetaData;
import static com.kingsrook.qbits.quicksearch.QuickSearchCatalog.require;


/*******************************************************************************
 ** Route to two independent indexes. Never put an external table into the
 ** host's configuration store or expose unfiltered candidate counts.
 *******************************************************************************/
public final class CatalogRecordSearch implements RecordSearchProviderInterface
{
   private final QuickSearchRecordSearchProvider host = new QuickSearchRecordSearchProvider();

   private static final String NAME = "quickSearchCatalog";


   private static final class Binding implements QSupplementalInstanceMetaData
   {
      private final String source;
      private final transient QuickSearchRuntime runtime;

      private Binding(String source, QuickSearchRuntime runtime)
      {
         this.source = source;
         this.runtime = runtime;
      }

      @Override public String getName() { return NAME; }
   }


   private static Binding binding()
   {
      var graph = QContext.getQInstance();
      return graph == null ? null : (Binding) graph.getSupplementalMetaData(NAME);
   }


   static void install(QInstance graph, String source, QuickSearchQBitConfig settings)
   {
      var providers = graph.getQBits().values().stream().map(q -> q.getConfig())
         .filter(QuickSearchQBitConfig.class::isInstance).map(QuickSearchQBitConfig.class::cast).toList();
      var provider = graph.getRecordSearchProvider();
      require(providers.size() == 1 && provider != null && QuickSearchRecordSearchProvider.class.getName().equals(provider.getName()),
         "Install the host Quick Search record provider before the catalog.");
      var original = providers.getFirst();
      require(original.getRuntime() != null && original != settings && original.getRuntime() != settings.getRuntime()
         && !settings.getOpensearchIndexName().equals(original.getOpensearchIndexName()),
         "Use separate Quick Search settings and aliases for the host and the catalog.");
      require(Boolean.TRUE.equals(original.getApplyRecordSecurityLocks()) && Boolean.TRUE.equals(settings.getServeCoreRecordSearch()),
         "Combined search requires host record security and the catalog record search.");
      var registry = MiddlewareSpecExtensionsMetaData.of(graph);
      var api = registry == null ? null : registry.getExtensions().get("quick-search");
      require(api != null && api.getSemanticVersion() != null && api.getSemanticVersion().startsWith("1.")
         && api.getSpecs().stream().filter(spec -> QuickSearchSuggestSpec.class.getName().equals(spec.getName())).count() == 1,
         "Install the standard Quick Search 1.x suggestions endpoint before the catalog.");
      require(graph.getSupplementalMetaData(NAME) == null, "A search catalog is already present.");
      graph.withSupplementalMetaData(new Binding(source, settings.getRuntime()));
      graph.withRecordSearchProvider(new QCodeReference(CatalogRecordSearch.class));
   }


   private static boolean custom(QTableMetaData table)
   {
      var binding = binding();
      return table != null && binding != null && binding.source.equals(table.getSourceQBitName());
   }

   @Override public boolean claimsTable(QTableMetaData table)
   {
      if(!custom(table)) return host.claimsTable(table);
      var search = binding().runtime;
      return search != null && !search.isRecordSearchBackingOff() && search.getTableConfig(table.getName()) != null
         && !QuickSearchFieldRules.hasProtectedPrimaryKey(table.getName());
   }

   @Override public RecordSearchOutput search(RecordSearchInput input) throws QException
   {
      // Core has already selected readable tables and bounded paging. It re-reads all
      // candidate keys under the session's row and field permissions before rendering.
      var graph = QContext.getQInstance();
      var partition = input.getTableNames().stream().distinct().collect(Collectors.partitioningBy(name -> custom(graph.getTable(name))));
      var standard = partition.get(false);
      var results = new ArrayList<RecordSearchResult>();
      var totals = new HashMap<String, Integer>();
      if(!standard.isEmpty())
      {
         var output = host.search(new RecordSearchInput().withTableNames(standard).withSearchTerm(input.getSearchTerm())
            .withSort(input.getSort()).withOffset(input.getOffset()).withLimitPerTable(input.getLimitPerTable())
            .withInputSource(input.getInputSource()));
         results.addAll(output.getResults());
         if(output.getTotalCountByTable() != null) totals.putAll(output.getTotalCountByTable());
      }
      var search = binding().runtime;
      var names = partition.get(true).stream().filter(name -> claimsTable(graph.getTable(name))).toList();
      String term = IndexingUtils.normalizeSearchText(input.getSearchTerm());
      if(!names.isEmpty() && term.length() >= QuickSearchAction.MIN_TERM_LENGTH)
      {
         int limit = input.getLimitPerTable() == null ? RecordSearchAction.DEFAULT_LIMIT_PER_TABLE : input.getLimitPerTable();
         int count = Math.min(RecordSearchAction.MAX_PROVIDER_IDS_PER_TABLE, limit * QuickSearchRecordSearchProvider.IDS_PER_LIMIT_MULTIPLIER);
         int offset = input.getOffset() == null ? 0 : Math.max(0, input.getOffset());
         Integer timeout = search.getConfig().getRecordSearchTimeoutMillis();
         try
         {
            var matches = search.getClient().searchRecordsPerTable(term, names, count, offset, true, search.getDiscoveredTables(),
               timeout == null ? QuickSearchQBitConfig.DEFAULT_RECORD_SEARCH_TIMEOUT_MILLIS : timeout);
            for(String name : names)
            {
               var table = matches.get(name);
               if(table == null || table.hits() == null) continue;
               for(var hit : table.hits())
               {
                  results.add(new RecordSearchResult().withTableName(name).withRecordId(hit.recordId()).withScore(hit.score()));
               }
               // Only core's filtered records can contribute to Catalog result counts.
            }
         }
         catch(QException | RuntimeException failure)
         {
            search.markRecordSearchFailed();
            throw new QException("Catalog search unavailable.", failure);
         }
      }
      return new RecordSearchOutput().withResults(results).withTotalCountByTable(totals);
   }


   /*******************************************************************************
    ** Keep the standard validation, status endpoint and existing host groups.
    ** Group scores are local to each index. Count only visible rows.
    *******************************************************************************/
   public static QuickSearchSuggest merge(QuickSearchSuggest original, List<String> requested, int limit, int cap) throws QException
   {
      var catalog = binding();
      if(catalog == null || catalog.runtime == null || catalog.runtime.isRecordSearchBackingOff()) return original;
      var search = catalog.runtime;
      var tables = search.getDiscoveredTables().stream().map(QuickSearchableTableConfig::getTableName)
         .filter(name -> requested == null || requested.contains(name)).toList();
      if(tables.isEmpty()) return original; // Empty means all tables to RecordSearchAction.
      var extra = suggestions(original.query(), tables, limit);
      if(extra.isEmpty()) return original;
      var combined = new ArrayList<QuickSearchSuggest.Group>();
      for(int i = 0; combined.size() < cap && (i < original.groups().size() || i < extra.size()); i++)
      {
         if(i < original.groups().size()) combined.add(original.groups().get(i));
         if(combined.size() < cap && i < extra.size()) combined.add(extra.get(i));
      }
      return new QuickSearchSuggest(original.query(), combined,
         original.truncated() || original.groups().size() + extra.size() > cap);
   }

   private static List<QuickSearchSuggest.Group> suggestions(String term, List<String> names, int limit) throws QException
   {
      var output = new RecordSearchAction().execute(new RecordSearchInput()
         .withSearchTerm(term).withTableNames(names).withLimitPerTable(limit + 1));
      var indexed = output.getTables().stream().filter(s -> s.getSource() == RecordSearchSource.PROVIDER)
         .map(RecordSearchTableSummary::getTableName).collect(Collectors.toSet());
      var groups = output.getResults().stream().filter(r -> indexed.contains(r.getTableName()))
         .collect(Collectors.groupingBy(RecordSearchResult::getTableName));
      return groups.values().stream().sorted(Comparator.<List<RecordSearchResult>>comparingDouble(hits ->
         hits.stream().map(RecordSearchResult::getScore).filter(java.util.Objects::nonNull)
            .mapToDouble(Double::doubleValue).max().orElse(Double.NEGATIVE_INFINITY))
         .reversed().thenComparing(hits -> hits.getFirst().getTableName())).map(hits ->
      {
         var first = hits.getFirst();
         var items = hits.stream().limit(limit).map(row ->
         {
            String label = row.getRecordLabel();
            if(label == null || label.isBlank()) label = row.getTableLabel() + " #" + row.getRecordId();
            return new QuickSearchSuggest.Item(row.getRecordId().toString(), label, null);
         }).toList();
         return new QuickSearchSuggest.Group(first.getTableName(), first.getTableLabel(), hits.size() > limit, items);
      }).toList();
   }
}
