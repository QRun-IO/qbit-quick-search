/*
 * Copyright (c) 2024 Kingsrook, LLC
 * SPDX-License-Identifier: Apache-2.0
 */

/*
 * Copyright 2024 Kingsrook, LLC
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


import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import com.kingsrook.qbits.quicksearch.config.QuickSearchConfigStore;
import com.kingsrook.qbits.quicksearch.diagnostics.DiagnosticEventRecorder;
import com.kingsrook.qbits.quicksearch.diagnostics.DiagnosticsRateLimiter;
import com.kingsrook.qbits.quicksearch.diagnostics.StatusCache;
import com.kingsrook.qbits.quicksearch.opensearch.QuickSearchOpenSearchClient;
import com.kingsrook.qbits.quicksearch.publisher.IndexEventPublisher;
import com.kingsrook.qbits.quicksearch.publisher.SynchronousIndexEventPublisher;
import com.kingsrook.qqq.backend.core.actions.tables.QueryAction;
import com.kingsrook.qqq.backend.core.cluster.ClusterCaches;
import com.kingsrook.qqq.backend.core.context.QContext;
import com.kingsrook.qqq.backend.core.exceptions.QException;
import com.kingsrook.qqq.backend.core.logging.QLogger;
import com.kingsrook.qqq.backend.core.model.actions.tables.query.QCriteriaOperator;
import com.kingsrook.qqq.backend.core.model.actions.tables.query.QFilterCriteria;
import com.kingsrook.qqq.backend.core.model.actions.tables.query.QQueryFilter;
import com.kingsrook.qqq.backend.core.model.actions.tables.query.QueryInput;
import com.kingsrook.qqq.backend.core.model.data.QRecord;
import com.kingsrook.qqq.backend.core.model.metadata.QInstance;
import com.kingsrook.qqq.backend.core.model.metadata.qbits.QBitMetaData;
import com.kingsrook.qqq.backend.core.model.session.QSystemUserSession;
import static com.kingsrook.qqq.backend.core.logging.LogUtils.logPair;


/*******************************************************************************
 ** Live state of one produced Quick Search QBit: its discovered tables, the
 ** lazily built OpenSearch client and publisher, and a short-lived cache of
 ** which tables are enabled.
 **
 ** One runtime exists per produced QBit. It hangs off the QBit's config
 ** (QuickSearchQBitConfig.getRuntime()), which the host's QInstance holds in
 ** QBitMetaData, so steps, listeners and actions resolve it from QContext with
 ** {@link #get()} rather than from JVM-global statics. Two QInstances in one
 ** JVM therefore no longer share state.
 **
 ** The tables declared in code (annotations, searchableTables) are kept as
 ** the code defaults; getDiscoveredTables() and getTableConfig() return the
 ** effective configs, which come from the config records once they are
 ** primed (see QuickSearchConfigStore for the precedence).
 *******************************************************************************/
public class QuickSearchRuntime
{
   private static final QLogger LOG = QLogger.getLogger(QuickSearchRuntime.class);

   private static final long ENABLED_CACHE_TTL_MILLIS = 60_000L;

   /*******************************************************************************
    ** Cluster cache name for every runtime's config cache (the config store's
    ** snapshot and settings, and the enabled flags). A config row edited on
    ** one node clears it on every node; the TTLs remain the safety net.
    *******************************************************************************/
   public static final String CONFIG_CACHE_NAME = "qbit-quick-search.config";

   private static final Set<QuickSearchRuntime> RUNTIMES = ClusterCaches.shared(CONFIG_CACHE_NAME,
      Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>())),
      QuickSearchRuntime::invalidateAllLocal, null);

   public static final long RECORD_SEARCH_BACKOFF_MILLIS = 30_000L;

   private final StatusCache statusCache = new StatusCache();

   private final QuickSearchQBitConfig config;

   private List<QuickSearchableTableConfig>        codeTables       = new ArrayList<>();
   private Map<String, QuickSearchableTableConfig> codeTablesByName = new LinkedHashMap<>();

   private final QuickSearchConfigStore configStore;

   private volatile QuickSearchOpenSearchClient client;
   private volatile IndexEventPublisher         publisher;
   private volatile boolean                     indexReady                     = false;
   private volatile boolean                     closed                         = false;
   private volatile long                        recordSearchBackoffUntilMillis = 0L;

   private final Map<String, CachedFlag> enabledCache  = new ConcurrentHashMap<>();
   private final Map<String, Long>       buildFailures = new ConcurrentHashMap<>();

   private volatile DiagnosticEventRecorder diagnosticEventRecorder;
   private final DiagnosticsRateLimiter     diagnosticsRateLimiter = new DiagnosticsRateLimiter();
   private final AtomicBoolean              validationRunning      = new AtomicBoolean(false);
   private final AtomicLong                 recordSearchFailures   = new AtomicLong();
   private final AtomicLong                 backoffDeclinedClaims  = new AtomicLong();
   private final Instant                    startedAt              = Instant.now();
   private volatile Instant                 lastRecordSearchFailureTime;
   private volatile QInstance               startInstance;
   private volatile String                  lastRecordSearchFailureMessage;



   /*******************************************************************************
    ** Instance-owned bounded administrative status cache.
    *******************************************************************************/
   public StatusCache getStatusCache()
   {
      return (statusCache);
   }



   /*******************************************************************************
    ** A cached enabled flag with the time it was read.
    *******************************************************************************/
   private record CachedFlag(boolean enabled, long readAtMillis)
   {
   }



   /*******************************************************************************
    ** Constructor
    *******************************************************************************/
   public QuickSearchRuntime(QuickSearchQBitConfig config)
   {
      this.config      = config;
      this.configStore = new QuickSearchConfigStore(this);
      RUNTIMES.add(this);
   }



   /*******************************************************************************
    ** Resolve the runtime of the Quick Search QBit registered in the current
    ** QContext's QInstance. Returns null when there is no QContext, no QInstance,
    ** no Quick Search QBit, or the QBit has not been produced yet.
    *******************************************************************************/
   public static QuickSearchRuntime get()
   {
      QInstance qInstance = QContext.getQInstance();
      if(qInstance == null || qInstance.getQBits() == null)
      {
         return (null);
      }

      for(QBitMetaData qBitMetaData : qInstance.getQBits().values())
      {
         if(qBitMetaData.getConfig() instanceof QuickSearchQBitConfig quickSearchConfig && quickSearchConfig.getRuntime() != null)
         {
            return (quickSearchConfig.getRuntime());
         }
      }

      return (null);
   }



   /*******************************************************************************
    ** Like {@link #get()}, but throws when no runtime can be resolved.
    *******************************************************************************/
   public static QuickSearchRuntime getOrThrow() throws QException
   {
      QuickSearchRuntime runtime = get();
      if(runtime == null)
      {
         throw (new QException("Quick Search QBit is not registered in the current QInstance (or has not been produced)"));
      }
      return (runtime);
   }



   /*******************************************************************************
    ** Getter for config
    *******************************************************************************/
   public QuickSearchQBitConfig getConfig()
   {
      return (this.config);
   }



   /*******************************************************************************
    ** The effective searchable tables (never null): from the config records
    ** once primed, else the code-declared ones.
    *******************************************************************************/
   public List<QuickSearchableTableConfig> getDiscoveredTables()
   {
      return (Collections.unmodifiableList(configStore.getTables()));
   }



   /*******************************************************************************
    ** Replace the code-declared tables (the defaults priming seeds).
    *******************************************************************************/
   public void setDiscoveredTables(List<QuickSearchableTableConfig> discoveredTables)
   {
      this.codeTables       = new ArrayList<>(discoveredTables == null ? List.of() : discoveredTables);
      this.codeTablesByName = new LinkedHashMap<>();
      for(QuickSearchableTableConfig tableConfig : this.codeTables)
      {
         this.codeTablesByName.put(tableConfig.getTableName(), tableConfig);
      }
      configStore.invalidate();
   }



   /*******************************************************************************
    ** The tables declared in code (annotations and searchableTables), never null.
    *******************************************************************************/
   public List<QuickSearchableTableConfig> getCodeTables()
   {
      return (Collections.unmodifiableList(this.codeTables));
   }



   /*******************************************************************************
    ** One code-declared table's config, or null.
    *******************************************************************************/
   public QuickSearchableTableConfig getCodeTableConfig(String tableName)
   {
      return (tableName == null ? null : codeTablesByName.get(tableName));
   }



   /*******************************************************************************
    ** Find the effective config for one table, or null when it is not indexed.
    *******************************************************************************/
   public QuickSearchableTableConfig getTableConfig(String tableName)
   {
      return (configStore.getTable(tableName));
   }



   /*******************************************************************************
    ** The store of the effective config records.
    *******************************************************************************/
   public QuickSearchConfigStore getConfigStore()
   {
      return (configStore);
   }



   /*******************************************************************************
    ** Whether an admin has paused all indexing (search keeps serving).
    *******************************************************************************/
   public boolean isIndexingPaused()
   {
      return (configStore.isIndexingPaused());
   }



   /*******************************************************************************
    ** Drop every cached config (a config row changed): on this node now, and
    ** on the other nodes through the cluster bus.
    *******************************************************************************/
   public void invalidateConfig()
   {
      invalidateConfigLocal();
      ClusterCaches.invalidate(CONFIG_CACHE_NAME);
   }



   /*******************************************************************************
    ** Drop this runtime's cached config on this node only.
    *******************************************************************************/
   void invalidateConfigLocal()
   {
      configStore.invalidate();
      enabledCache.clear();
   }



   /*******************************************************************************
    ** Drop the cached config of every live runtime on this node (a cluster
    ** invalidation arrived).
    *******************************************************************************/
   private static void invalidateAllLocal()
   {
      List<QuickSearchRuntime> runtimes;
      synchronized(RUNTIMES)
      {
         runtimes = new ArrayList<>(RUNTIMES);
      }
      for(QuickSearchRuntime runtime : runtimes)
      {
         runtime.invalidateConfigLocal();
      }
   }



   /*******************************************************************************
    ** Return the OpenSearch client, building it on first use. Building the
    ** client does not contact the cluster; {@link #ensureIndexReady()} does.
    *******************************************************************************/
   public QuickSearchOpenSearchClient getClient() throws QException
   {
      QuickSearchOpenSearchClient existing = client;
      if(existing != null)
      {
         return (existing);
      }

      synchronized(this)
      {
         if(client == null)
         {
            client = new QuickSearchOpenSearchClient(config);
         }
         return (client);
      }
   }



   /*******************************************************************************
    ** Make sure the index (or alias) exists with the current mapping. Runs the
    ** check once per runtime; a failure leaves it unready so the next call
    ** retries.
    *******************************************************************************/
   public void ensureIndexReady() throws QException
   {
      if(indexReady)
      {
         return;
      }

      synchronized(this)
      {
         if(!indexReady)
         {
            getClient().ensureIndexExists();
            indexReady = true;
         }
      }
   }



   /*******************************************************************************
    ** Whether {@link #ensureIndexReady()} has succeeded.
    *******************************************************************************/
   public boolean isIndexReady()
   {
      return (indexReady);
   }



   /*******************************************************************************
    ** Return the publisher: the host-supplied one from config, else a
    ** SynchronousIndexEventPublisher over this runtime's client.
    *******************************************************************************/
   public IndexEventPublisher getPublisher() throws QException
   {
      IndexEventPublisher existing = publisher;
      if(existing != null)
      {
         return (existing);
      }

      synchronized(this)
      {
         if(publisher == null)
         {
            if(config.getIndexEventPublisher() != null)
            {
               publisher = config.getIndexEventPublisher();
            }
            else
            {
               publisher = new SynchronousIndexEventPublisher(getClient(), this::getTableConfig, config.getBulkBatchSize());
            }
         }
         return (publisher);
      }
   }



   /*******************************************************************************
    ** Whether a table is enabled for indexing and search, per its
    ** quick_search_index row. A table with no row yet is enabled. Results are
    ** cached for one minute; a failed lookup is treated as enabled so indexing
    ** does not stop because the operational table is unreachable.
    *******************************************************************************/
   public boolean isTableEnabled(String tableName)
   {
      QuickSearchableTableConfig tableConfig = getTableConfig(tableName);
      if(tableConfig == null)
      {
         return (false);
      }
      if(tableConfig.getEnabled() != null)
      {
         return (tableConfig.getEnabled());
      }

      long       now    = System.currentTimeMillis();
      CachedFlag cached = enabledCache.get(tableName);
      if(cached != null && now - cached.readAtMillis() < ENABLED_CACHE_TTL_MILLIS)
      {
         return (cached.enabled());
      }

      boolean enabled = readEnabledFlag(tableName);
      enabledCache.put(tableName, new CachedFlag(enabled, now));
      return (enabled);
   }



   /*******************************************************************************
    ** When a queued build of the table last failed on this server (0: never).
    *******************************************************************************/
   public long getLastBuildFailureMillis(String tableName)
   {
      return (buildFailures.getOrDefault(tableName, 0L));
   }



   /*******************************************************************************
    ** Remember that a queued build of the table failed now.
    *******************************************************************************/
   public void recordBuildFailure(String tableName)
   {
      buildFailures.put(tableName, System.currentTimeMillis());
   }



   /*******************************************************************************
    ** Forget a table's build failure (it built).
    *******************************************************************************/
   public void clearBuildFailure(String tableName)
   {
      buildFailures.remove(tableName);
   }



   /*******************************************************************************
    ** How many enabled flags are cached (for tests).
    *******************************************************************************/
   int getCachedEnabledFlagCount()
   {
      return (enabledCache.size());
   }



   /*******************************************************************************
    ** Forget cached enabled flags (after an operator toggles a table).
    *******************************************************************************/
   public void invalidateEnabledCache()
   {
      enabledCache.clear();
   }



   /*******************************************************************************
    ** Record that a core record search through OpenSearch failed. For the next
    ** RECORD_SEARCH_BACKOFF_MILLIS the record-search provider claims no tables,
    ** so core searches them itself at once instead of waiting for another
    ** timeout on every search while OpenSearch is down.
    *******************************************************************************/
   public void markRecordSearchFailed()
   {
      markRecordSearchFailed(null);
   }



   /*******************************************************************************
    ** As markRecordSearchFailed(), also counting the failure and keeping its
    ** message and time for the diagnostics.
    *******************************************************************************/
   public void markRecordSearchFailed(String message)
   {
      recordSearchBackoffUntilMillis = System.currentTimeMillis() + RECORD_SEARCH_BACKOFF_MILLIS;
      recordSearchFailures.incrementAndGet();
      lastRecordSearchFailureTime    = Instant.now();
      lastRecordSearchFailureMessage = message;
   }



   /*******************************************************************************
    ** Milliseconds left in the current record-search backoff (0 when none).
    *******************************************************************************/
   public long getRecordSearchBackoffRemainingMillis()
   {
      return (Math.max(0L, recordSearchBackoffUntilMillis - System.currentTimeMillis()));
   }



   /*******************************************************************************
    ** Count a table the provider declined because of a backoff (core searched
    ** it with its own search instead).
    *******************************************************************************/
   public void countBackoffDeclinedClaim()
   {
      backoffDeclinedClaims.incrementAndGet();
   }



   /*******************************************************************************
    ** Record searches through OpenSearch that failed since this runtime started.
    *******************************************************************************/
   public long getRecordSearchFailureCount()
   {
      return (recordSearchFailures.get());
   }



   /*******************************************************************************
    ** Table searches core ran itself because the provider was backing off,
    ** since this runtime started.
    *******************************************************************************/
   public long getBackoffDeclinedClaimCount()
   {
      return (backoffDeclinedClaims.get());
   }



   /*******************************************************************************
    ** When the last record search through OpenSearch failed (null when none).
    *******************************************************************************/
   public Instant getLastRecordSearchFailureTime()
   {
      return (lastRecordSearchFailureTime);
   }



   /*******************************************************************************
    ** The last record-search failure's message (null when none).
    *******************************************************************************/
   public String getLastRecordSearchFailureMessage()
   {
      return (lastRecordSearchFailureMessage);
   }



   /*******************************************************************************
    ** When this runtime was created.
    *******************************************************************************/
   public Instant getStartedAt()
   {
      return (startedAt);
   }



   /*******************************************************************************
    ** The diagnostic event recorder, built on first use.
    *******************************************************************************/
   public DiagnosticEventRecorder getDiagnosticEventRecorder()
   {
      DiagnosticEventRecorder existing = diagnosticEventRecorder;
      if(existing != null)
      {
         return (existing);
      }
      synchronized(this)
      {
         if(diagnosticEventRecorder == null)
         {
            diagnosticEventRecorder = new DiagnosticEventRecorder(config);
         }
         return (diagnosticEventRecorder);
      }
   }



   /*******************************************************************************
    ** The per-user rate limiter of the diagnostic tools.
    *******************************************************************************/
   public DiagnosticsRateLimiter getDiagnosticsRateLimiter()
   {
      return (diagnosticsRateLimiter);
   }



   /*******************************************************************************
    ** Claim the single validation slot of this JVM; false when a validation is
    ** already running. Release with endValidation().
    *******************************************************************************/
   public boolean beginValidation()
   {
      return (validationRunning.compareAndSet(false, true));
   }



   /*******************************************************************************
    ** Release the validation slot.
    *******************************************************************************/
   public void endValidation()
   {
      validationRunning.set(false);
   }



   /*******************************************************************************
    ** Whether core record search is backing off after a recent failure.
    *******************************************************************************/
   public boolean isRecordSearchBackingOff()
   {
      return (System.currentTimeMillis() < recordSearchBackoffUntilMillis);
   }



   /*******************************************************************************
    ** End a record-search backoff early (an operator or test knows OpenSearch is
    ** back).
    *******************************************************************************/
   public void clearRecordSearchBackoff()
   {
      recordSearchBackoffUntilMillis = 0L;
   }



   /*******************************************************************************
    ** Read the enabled flag from the quick_search_index row.
    *******************************************************************************/
   private boolean readEnabledFlag(String tableName)
   {
      try
      {
         if(QContext.getQInstance() == null || QContext.getQInstance().getTable(config.getQuickSearchIndexTableName()) == null)
         {
            return (true);
         }

         QueryInput queryInput = new QueryInput();
         queryInput.setTableName(config.getQuickSearchIndexTableName());
         queryInput.setFilter(new QQueryFilter(new QFilterCriteria("tableName", QCriteriaOperator.EQUALS, tableName)));
         List<QRecord> rows = new QueryAction().execute(queryInput).getRecords();

         if(rows == null || rows.isEmpty())
         {
            return (true);
         }

         Boolean enabled = rows.get(0).getValueBoolean("enabled");
         return (enabled == null || enabled);
      }
      catch(Exception e)
      {
         LOG.warn("Could not read enabled flag for table; treating as enabled", e, logPair("tableName", tableName));
         return (true);
      }
   }



   /*******************************************************************************
    ** Start the runtime per the configured startup mode: FAIL_FAST throws when
    ** the index cannot be prepared; DEGRADED logs and continues. A LinkageError
    ** (an optional library such as the AWS SDK missing while the client is
    ** built) follows the same modes, with a message naming the missing class,
    ** so a DEGRADED host still boots.
    *******************************************************************************/
   public void start() throws QException
   {
      primeConfig();

      try
      {
         ensureIndexReady();
      }
      catch(LinkageError e)
      {
         String message = "Quick Search could not load a class to build its OpenSearch client [" + e.getMessage()
            + "]; authMode AWS_SIGV4 needs the optional AWS SDK v2 dependencies (apache-client, sts) on the classpath";
         if(config.getStartupMode() == QuickSearchStartupMode.DEGRADED)
         {
            LOG.warn(message + "; Quick Search is running degraded", e, logPair("indexName", config.getOpensearchIndexName()));
            return;
         }

         throw (new QException(message, e));
      }
      catch(Exception e)
      {
         if(config.getStartupMode() == QuickSearchStartupMode.DEGRADED)
         {
            LOG.warn("OpenSearch is not reachable; Quick Search is running degraded and will retry on first use", e,
               logPair("indexName", config.getOpensearchIndexName()));
            return;
         }

         throw (new QException("Quick Search could not prepare its OpenSearch index [" + config.getOpensearchIndexName()
            + "]; set startupMode=DEGRADED to boot without it: " + e.getMessage(), e));
      }
   }



   /*******************************************************************************
    ** Prime the config records from the code defaults (never throws; a failure
    ** is retried on later use). Runs in a system session when no QContext is
    ** set, as when a launcher starts the runtime service.
    *******************************************************************************/
   void primeConfig()
   {
      try
      {
         if(QContext.getQInstance() != null)
         {
            configStore.tryPrime();
            return;
         }

         QInstance qInstance = startInstance;
         if(qInstance == null)
         {
            return;
         }
         QContext.init(qInstance, new QSystemUserSession(qInstance));
         try
         {
            configStore.tryPrime();
         }
         finally
         {
            QContext.clear();
         }
      }
      catch(Exception e)
      {
         LOG.warn("Quick Search could not prime its config records at startup; it retries on first use", e);
      }
   }



   /*******************************************************************************
    ** The instance to prime against when the runtime is started without a
    ** QContext (QuickSearchRuntimeService.start sets it).
    *******************************************************************************/
   public void setStartInstance(QInstance startInstance)
   {
      this.startInstance = startInstance;
   }



   /*******************************************************************************
    ** Close the publisher and client. Safe to call more than once.
    *******************************************************************************/
   public synchronized void close()
   {
      if(closed)
      {
         return;
      }
      closed = true;
      RUNTIMES.remove(this);
      statusCache.close();

      if(publisher != null)
      {
         try
         {
            publisher.close();
         }
         catch(Exception e)
         {
            LOG.warn("Error closing Quick Search publisher", e);
         }
      }

      if(diagnosticEventRecorder != null)
      {
         diagnosticEventRecorder.close();
      }

      if(client != null)
      {
         client.close();
      }

      indexReady = false;
   }

}
