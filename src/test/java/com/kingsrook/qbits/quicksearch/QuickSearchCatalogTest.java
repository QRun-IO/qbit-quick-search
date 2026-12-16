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
import com.kingsrook.qbits.quicksearch.api.extension.CatalogSearch;
import com.kingsrook.qqq.backend.core.context.QContext;
import com.kingsrook.qqq.backend.core.model.data.QRecord;
import com.kingsrook.qqq.backend.core.model.metadata.QAuthenticationType;
import com.kingsrook.qqq.backend.core.model.metadata.QBackendMetaData;
import com.kingsrook.qqq.backend.core.model.metadata.authentication.QAuthenticationMetaData;
import com.kingsrook.qqq.backend.core.modules.backend.implementations.memory.MemoryBackendModule;
import com.kingsrook.qqq.backend.core.model.metadata.QInstance;
import com.kingsrook.qqq.backend.core.model.metadata.fields.QFieldMetaData;
import com.kingsrook.qqq.backend.core.model.metadata.fields.QFieldType;
import com.kingsrook.qqq.backend.core.model.metadata.tables.QTableMetaData;
import com.kingsrook.qqq.backend.core.model.session.QSystemUserSession;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;


/*******************************************************************************
 ** No running server is needed to bind, validate or encode a projection.
 *******************************************************************************/
class QuickSearchCatalogTest
{
   private static final String OWNER = "customer:catalog";
   private static final CatalogSearch.Table TABLE = new CatalogSearch.Table("orders", "id", List.of("name"));

   private final QuickSearchQBitConfig config = new QuickSearchQBitConfig().withBackendName("db")
      .withOpensearchUrl("http://127.0.0.1:1").withOpensearchIndexName("orders-test");

   private QInstance graph() throws Exception
   {
      var instance = new QInstance();
      instance.addBackend(new QBackendMetaData().withName("db").withBackendType(MemoryBackendModule.class));
      instance.withInstanceDefaultAuthentication(new QAuthenticationMetaData().withName("anonymous").withType(QAuthenticationType.FULLY_ANONYMOUS));
      instance.addTable(new QTableMetaData().withName("orders").withBackendName("db").withSourceQBitName(OWNER).withPrimaryKeyField("id")
         .withField(new QFieldMetaData("id", QFieldType.INTEGER))
         .withField(new QFieldMetaData("name", QFieldType.STRING))
         .withField(new QFieldMetaData("hidden", QFieldType.STRING).withIsHidden(true)));
      return instance;
   }


   @AfterEach
   void clear()
   {
      QContext.clear();
   }


   @Test
   void standaloneCatalogIsNotANormalEmptyConfiguration() throws Exception
   {
      var graph = graph();
      var errors = new ArrayList<String>();
      config.validate(graph, errors);
      assertFalse(errors.isEmpty());
      try(var search = config.openCatalog(OWNER, false))
      {
         search.contribute(graph);
         assertNotNull(graph.getRecordSearchProvider());
         assertThrows(IllegalArgumentException.class, () -> search.contribute(graph));
         assertThrows(IllegalArgumentException.class, () -> config.openCatalog(OWNER, true));
         assertThrows(IllegalArgumentException.class, () -> search.produceHost(graph, config));
      }
   }


   @Test
   void onlyThePublishedGraphWithASessionReceivesTheProjection() throws Exception
   {
      var graph = graph();
      try(var search = config.openCatalog(OWNER, false))
      {
         search.contribute(graph);
         var target = search.prepare(graph, List.of(TABLE));
         var runtime = config.getRuntime();
         QContext.init(graph, new QSystemUserSession(graph));
         assertNull(runtime.getTableConfig("orders"));
         var row = new QRecord().withValue("id", 3).withValue("name", "Order 3");
         assertNotNull(target.document("orders", row));
         assertThrows(IllegalArgumentException.class, () -> target.document("other", row));
         target.activate();
         assertEquals(List.of("name"), runtime.getTableConfig("orders").getSearchableFields());
         QContext.clear();
         assertTrue(runtime.getDiscoveredTables().isEmpty());
         var preview = graph();
         QContext.init(preview, new QSystemUserSession(preview));
         assertNull(runtime.getTableConfig("orders"));
         QContext.init(graph, new QSystemUserSession(graph));
         assertEquals(1, runtime.getDiscoveredTables().size());
         search.offline();
         assertNull(runtime.getTableConfig("orders"));
      }
   }


   @Test
   void rejectsInsecureSettingsAndForeignOrProtectedProjections() throws Exception
   {
      var graph = graph();
      config.withApplyRecordSecurityLocks(false);
      assertThrows(IllegalArgumentException.class, () -> config.openCatalog(OWNER, false));
      config.withApplyRecordSecurityLocks(true);
      try(var search = config.openCatalog(OWNER, false))
      {
         search.contribute(graph);
         for(var field : List.of("hidden", "absent"))
         {
            var unsafe = new CatalogSearch.Table("orders", "id", List.of(field));
            assertThrows(IllegalArgumentException.class, () -> search.prepare(graph, List.of(unsafe)));
         }
         graph.getTable("orders").withSourceQBitName("other");
         assertThrows(IllegalArgumentException.class, () -> search.prepare(graph, List.of(TABLE)));
         config.withOpensearchIndexName("new-target");
         assertThrows(IllegalArgumentException.class, () -> search.prepare(graph, List.of()));
      }
   }


   @Test
   void cannotWriteThroughAnUnrelatedAliasOrAfterShutdown() throws Exception
   {
      var graph = graph();
      CatalogSearch.Target target;
      try(var search = config.openCatalog(OWNER, false))
      {
         search.contribute(graph);
         target = search.prepare(graph, List.of(TABLE));
         assertThrows(IllegalArgumentException.class, () -> target.swap("another-index"));
         assertThrows(IllegalArgumentException.class, () -> target.discard("another-index"));
         assertThrows(IllegalArgumentException.class, () -> target.discard("orders-test"));
         assertThrows(IllegalArgumentException.class, () -> target.refresh("another-index"));
         assertThrows(IllegalArgumentException.class, () -> target.remove(List.of(new CatalogSearch.Key("other", "1"))));
      }
      assertThrows(IllegalArgumentException.class, target::activate);
      assertThrows(IllegalArgumentException.class, () -> target.refresh("orders-test"));
   }
}
