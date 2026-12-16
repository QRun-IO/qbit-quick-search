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
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import com.kingsrook.qbits.quicksearch.actions.QuickSearchRecordSearchProvider;
import com.kingsrook.qbits.quicksearch.api.QuickSearchApi;
import com.kingsrook.qbits.quicksearch.api.extension.CatalogSearch;
import com.kingsrook.qbits.quicksearch.opensearch.OpenSearchDocument;
import com.kingsrook.qbits.quicksearch.processes.IndexingUtils;
import com.kingsrook.qqq.backend.core.context.QContext;
import com.kingsrook.qqq.backend.core.exceptions.QException;
import com.kingsrook.qqq.backend.core.model.data.QRecord;
import com.kingsrook.qqq.backend.core.model.metadata.QInstance;
import com.kingsrook.qqq.backend.core.model.metadata.code.QCodeReference;
import com.kingsrook.qqq.middleware.javalin.specs.extensions.MiddlewareSpecExtensionsMetaData;


/*******************************************************************************
 ** Dedicated alias for an externally published catalog. Metadata previews
 ** never start a client and cannot close an already serving host runtime.
 *******************************************************************************/
final class QuickSearchCatalog implements CatalogSearch
{
   private final String source;
   private final String alias;
   private volatile boolean closed;
   private final QuickSearchQBitConfig config;
   private final QuickSearchRuntime runtime;
   private final boolean alongsideHost;
   private volatile Ready ready;
   private final Object hostLock = new Object();
   private QuickSearchRuntime producedHost;

   private record Ready(QInstance graph, Map<String, QuickSearchableTableConfig> tables) {}
   private record Encoded(Target owner, OpenSearchDocument document) implements Document {}


   QuickSearchCatalog(QuickSearchQBitConfig settings, String source, boolean alongsideHost)
   {
      require(source != null && !source.isBlank(), "Provide the source QBit for catalog search.");
      this.source = source;
      alias = settings.getOpensearchIndexName();
      require(alias != null && !alias.isBlank(), "A catalog alias is required.");
      this.alongsideHost = alongsideHost;
      config = settings;
      require(settings.getRuntime() == null, "Use fresh Quick Search settings for the catalog.");
      require(Boolean.TRUE.equals(settings.getApplyRecordSecurityLocks()), "Quick Search requires row security.");
      require((settings.getSearchableTables() == null || settings.getSearchableTables().isEmpty())
         && (settings.getSearchableEntityClasses() == null || settings.getSearchableEntityClasses().isEmpty()),
         "The catalog manages the list of indexed tables for this alias.");
      runtime = new QuickSearchRuntime(settings)
      {
         private Map<String, QuickSearchableTableConfig> active()
         {
            var snapshot = ready;
            return snapshot != null && !closed && config.getRuntime() == this && alias.equals(config.getOpensearchIndexName())
               && Boolean.TRUE.equals(config.getApplyRecordSecurityLocks()) && snapshot.graph == QContext.getQInstance() && QContext.getQSession() != null
               ? snapshot.tables : Map.of();
         }

         @Override public List<QuickSearchableTableConfig> getDiscoveredTables()
         {
            return List.copyOf(active().values());
         }

         @Override public QuickSearchableTableConfig getTableConfig(String tableName)
         {
            return active().get(tableName);
         }
      };
      settings.setRuntime(runtime);
   }


   static void require(boolean valid, String message)
   {
      if(!valid)
      {
         throw new IllegalArgumentException(message);
      }
   }


   private void checkConfig()
   {
      require(!closed && alias.equals(config.getOpensearchIndexName()) && config.getRuntime() == runtime
         && Boolean.TRUE.equals(config.getApplyRecordSecurityLocks())
         && (config.getSearchableTables() == null || config.getSearchableTables().isEmpty())
         && (config.getSearchableEntityClasses() == null || config.getSearchableEntityClasses().isEmpty()),
         "Use an open catalog with unchanged settings and record security.");
   }


   @Override
   public void produceHost(QInstance graph, Settings fresh) throws QException
   {
      require(fresh instanceof QuickSearchQBitConfig, "Supply fresh host Quick Search settings.");
      synchronized(hostLock)
      {
         checkConfig();
         attachHost(graph, (QuickSearchQBitConfig) fresh);
      }
   }


   private void attachHost(QInstance graph, QuickSearchQBitConfig host) throws QException
   {
      require(alongsideHost && !closed && host != null && host != config && host.getRuntime() == null,
         "Supply fresh host Quick Search settings for every metadata graph.");
      require(host.getStartupMode() == QuickSearchStartupMode.DEGRADED,
         "Start host Quick Search through the QQQ runtime service, outside design previews.");
      require(!config.getOpensearchIndexName().equals(host.getOpensearchIndexName())
         && Boolean.TRUE.equals(host.getApplyRecordSecurityLocks()) && Boolean.TRUE.equals(host.getServeCoreRecordSearch()),
         "Use separate aliases and enable host record search with record security.");
      require(graph.getRecordSearchProvider() == null && graph.getQBits().values().stream()
         .noneMatch(q -> q.getConfig() instanceof QuickSearchQBitConfig), "Quick Search is already installed on this graph.");
      try
      {
         new QuickSearchQBitProducer().withConfig(host).produce(graph);
         if(producedHost == null)
         {
            producedHost = host.getRuntime();
         }
         else
         {
            require(producedHost.getConfig().getOpensearchIndexName().equals(host.getOpensearchIndexName())
               && producedHost.getConfig().getBackendName().equals(host.getBackendName())
               && producedHost.getCodeTables().stream().map(QuickSearchableTableConfig::getTableName).sorted().toList()
                  .equals(host.getRuntime().getCodeTables().stream().map(QuickSearchableTableConfig::getTableName).sorted().toList()),
               "Host Quick Search configuration changed. Restart the catalog with consistent settings.");
         }
      }
      finally
      {
         if(host.getRuntime() != null && host.getRuntime() != producedHost)
         {
            host.getRuntime().close();
            host.setRuntime(producedHost);
         }
      }
   }


   @Override
   public void contribute(QInstance graph)
   {
      checkConfig();
      var errors = new ArrayList<String>();
      config.validateCatalog(graph, errors);
      require(errors.isEmpty(), "Invalid Quick Search configuration. Check the backend and connection settings.");
      if(alongsideHost)
      {
         CatalogRecordSearch.install(graph, source, config);
         return;
      }
      require(graph.getRecordSearchProvider() == null && graph.getQBits().values().stream()
         .noneMatch(q -> q.getConfig() instanceof QuickSearchQBitConfig), "A search provider is already configured.");
      graph.addQBit(new QuickSearchQBitProducer().withConfig(config).getQBitMetaData());
      graph.withRecordSearchProvider(new QCodeReference(QuickSearchRecordSearchProvider.class));
      MiddlewareSpecExtensionsMetaData.ofOrWithNew(graph).withExtension(QuickSearchApi.extension());
   }


   @Override
   public Target prepare(QInstance graph, List<Table> fields) throws QException
   {
      checkConfig();
      var tables = fields.stream().map(spec ->
      {
         var table = graph.getTable(spec.name());
         var names = spec.fields();
         require(table != null && source.equals(table.getSourceQBitName())
            && spec.primaryKey() != null && spec.primaryKey().equals(table.getPrimaryKeyField())
            && names.stream().allMatch(name -> config.isIndexable(table, name)),
            "Invalid search fields or source for a catalog table.");
         return new QuickSearchableTableConfig().withTableName(spec.name()).withPrimaryKeyField(spec.primaryKey())
            .withEnabled(true).withSearchableFields(names).withRecordLabelFormat("%s")
            .withRecordLabelFields(List.of(names.getFirst())).withMaxFieldLength(config.getMaxFieldLength())
            .withFieldIncludeLabels(names.stream().collect(Collectors.toMap(name -> name, name -> false)))
            .withFieldWeights(names.stream().collect(Collectors.toMap(name -> name, name -> 1)));
      }).collect(Collectors.toUnmodifiableMap(QuickSearchableTableConfig::getTableName, table -> table));
      var client = runtime.getClient();
      require(alias.equals(client.getIndexName()), "Search alias differs from the installed target.");
      return new Target()
      {
         // The only writable names are our configured alias and the physical
         // index this target created. Never delete an index after a swap attempt.
         private String building;

         private void writable(String index, boolean allowAlias)
         {
            checkConfig();
            require((allowAlias && alias.equals(index)) || (building != null && building.equals(index)),
               "Index does not belong to this catalog build.");
         }

         @Override public Set<String> physicalIndexes() throws QException
         {
            checkConfig();
            return client.getPhysicalIndexes();
         }

         @Override public boolean exists() throws QException
         {
            checkConfig();
            return client.indexExists();
         }

         @Override public String create(String suffix) throws QException
         {
            checkConfig();
            require(building == null && suffix != null && suffix.matches("-[a-z0-9_-]{1,100}"), "Invalid index suffix or active build.");
            String next = client.newPhysicalIndexName() + suffix;
            client.createPhysicalIndex(next);
            building = next;
            return next;
         }

         @Override public void discard(String index) throws QException
         {
            writable(index, false);
            client.deletePhysicalIndex(index);
            building = null;
         }

         @Override public void swap(String index) throws QException
         {
            writable(index, false);
            building = null;
            client.swapAliasTo(index);
         }

         @Override public void refresh(String index) throws QException
         {
            writable(index, true);
            client.refreshIndex(index);
         }

         @Override public Document document(String table, QRecord row)
         {
            checkConfig();
            require(tables.containsKey(table), "Unknown catalog table.");
            var value = IndexingUtils.buildDocument(row, tables.get(table));
            return value == null ? null : new Encoded(this, value);
         }

         @Override public void put(String index, List<Document> documents) throws QException
         {
            writable(index, true);
            if(documents.isEmpty()) return;
            var batch = documents.stream().map(document ->
            {
               require(document instanceof Encoded encoded && encoded.owner() == this, "Foreign catalog document.");
               return ((Encoded) document).document();
            }).toList();
            var result = client.indexDocuments(index, batch, batch.size());
            if(!Boolean.TRUE.equals(result.isFullySuccessful()) || result.getSuccessCount() != documents.size())
            {
               throw new QException("Quick Search rejected an indexing batch.");
            }
         }

         @Override public void remove(List<Key> keys) throws QException
         {
            checkConfig();
            if(keys.isEmpty()) return;
            require(keys.stream().allMatch(key -> tables.containsKey(key.table()) && key.id() != null), "Invalid catalog key.");
            var ids = keys.stream().map(k -> OpenSearchDocument.buildDocumentId(k.table(), k.id())).toList();
            if(!Boolean.TRUE.equals(client.deleteDocuments(ids, ids.size()).isFullySuccessful()))
            {
               throw new QException("Quick Search rejected document removal.");
            }
         }

         @Override public void activate()
         {
            synchronized(hostLock)
            {
               checkConfig();
               ready = new Ready(graph, tables);
            }
         }
      };
   }

   @Override public void offline() { ready = null; }

   @Override public void close()
   {
      synchronized(hostLock)
      {
         if(closed) return;
         closed = true;
         offline();
         runtime.close();
         if(producedHost != null) producedHost.close();
      }
   }
}
