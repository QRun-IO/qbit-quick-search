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
import java.util.List;
import java.util.Map;
import com.kingsrook.qbits.quicksearch.actions.QuickSearchRecordSearchProvider;
import com.kingsrook.qbits.quicksearch.annotations.QuickSearchField;
import com.kingsrook.qbits.quicksearch.annotations.QuickSearchable;
import com.kingsrook.qbits.quicksearch.listeners.QuickSearchRecordChangeListener;
import com.kingsrook.qqq.backend.core.actions.tables.RecordSearchProviderInterface;
import com.kingsrook.qqq.backend.core.context.QContext;
import com.kingsrook.qqq.backend.core.exceptions.QException;
import com.kingsrook.qqq.backend.core.logging.CollectedLogMessage;
import com.kingsrook.qqq.backend.core.logging.QCollectingLogger;
import com.kingsrook.qqq.backend.core.logging.QLogger;
import com.kingsrook.qqq.backend.core.model.actions.tables.search.RecordSearchInput;
import com.kingsrook.qqq.backend.core.model.actions.tables.search.RecordSearchOutput;
import com.kingsrook.qqq.backend.core.model.metadata.QAuthenticationType;
import com.kingsrook.qqq.backend.core.model.metadata.QBackendMetaData;
import com.kingsrook.qqq.backend.core.model.metadata.QInstance;
import com.kingsrook.qqq.backend.core.model.metadata.authentication.QAuthenticationMetaData;
import com.kingsrook.qqq.backend.core.model.metadata.code.QCodeReference;
import com.kingsrook.qqq.backend.core.model.metadata.fields.QFieldMetaData;
import com.kingsrook.qqq.backend.core.model.metadata.fields.QFieldType;
import com.kingsrook.qqq.backend.core.model.metadata.permissions.PermissionLevel;
import com.kingsrook.qqq.backend.core.model.metadata.scheduleing.quartz.QuartzSchedulerMetaData;
import com.kingsrook.qqq.backend.core.model.metadata.tables.QTableMetaData;
import com.kingsrook.qqq.backend.core.model.session.QSession;
import com.kingsrook.qqq.backend.core.modules.backend.implementations.memory.MemoryBackendModule;
import com.kingsrook.qqq.backend.core.modules.backend.implementations.memory.MemoryRecordStore;
import org.apache.logging.log4j.Level;
import org.json.JSONObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;


/*******************************************************************************
 ** Tests for QuickSearchQBitProducer.
 **
 ** Note: OpenSearch client creation will fail in these tests because no
 ** OpenSearch instance is running. The producer is designed to log a warning
 ** and continue in this case, so we can still verify metadata production.
 *******************************************************************************/
class QuickSearchQBitProducerTest
{
   private static final String BACKEND_NAME = "memory";
   private static final String SOURCE_TABLE = "person";



   /***************************************************************************
    ** Test annotated entity: person table with @QuickSearchField annotations.
    ***************************************************************************/
   @QuickSearchable(tableName = "person", basepullIntervalMinutes = 10, basepullTimestampField = "modifyDate")
   static class PersonEntity
   {
      @QuickSearchField(weight = 3, includeLabel = true)
      private String firstName;

      @QuickSearchField(weight = 2)
      private String lastName;

      @QuickSearchField
      private String email;

      private String internalField;
   }



   /***************************************************************************
    ** Test annotated entity using fields() array instead of @QuickSearchField.
    ***************************************************************************/
   @QuickSearchable(tableName = "order", fields = {"orderNumber", "customerName"}, basepullIntervalMinutes = 15)
   static class OrderEntity
   {
      private String orderNumber;
      private String customerName;
   }



   /***************************************************************************
    ** Entity class without @QuickSearchable annotation.
    ***************************************************************************/
   static class UnannotatedEntity
   {
      private String name;
   }



   /***************************************************************************
    ** Test entity with fields core search must not get: hidden, password and
    ** non-text, plus an integer field it may get.
    ***************************************************************************/
   @QuickSearchable(tableName = "account")
   static class AccountEntity
   {
      @QuickSearchField
      private String name;

      @QuickSearchField
      private Integer accountNumber;

      @QuickSearchField
      private String secretNote;

      @QuickSearchField
      private String password;

      @QuickSearchField
      private Instant openedAt;
   }



   /***************************************************************************
    ** Test entity whose only searchable field is a date.
    ***************************************************************************/
   @QuickSearchable(tableName = "event")
   static class EventEntity
   {
      @QuickSearchField
      private Instant occurredAt;
   }



   /*******************************************************************************
    ** Represent an annotated entity with a missing field.
    ******************************************************************************/
   @QuickSearchable(tableName = "person")
   static class BadFieldEntity
   {
      @QuickSearchField
      private String nope;
   }



   /***************************************************************************
    ** Annotated entity on a table without the default modifyDate field.
    ***************************************************************************/
   @QuickSearchable(tableName = "tag")
   static class TagEntity
   {
      @QuickSearchField
      private String body;
   }



   /*******************************************************************************
    ** Set up a host instance.
    ******************************************************************************/
   @BeforeEach
   void setUp()
   {
      MemoryRecordStore.getInstance().reset();
      QuickSearchQBitContext.clear();
   }



   /*******************************************************************************
    ** Clear the test context.
    ******************************************************************************/
   @AfterEach
   void tearDown()
   {
      QContext.clear();
      QuickSearchQBitContext.clear();
   }



   /***************************************************************************
    ** Test that produce creates operational tables in the QInstance.
    ***************************************************************************/
   @Test
   void testProduce_createsOperationalTables() throws QException
   {
      QInstance qInstance = buildQInstance();
      QContext.init(qInstance, new QSession());

      QuickSearchQBitProducer producer = new QuickSearchQBitProducer()
         .withConfig(buildValidConfig());

      producer.produce(qInstance);

      assertThat(qInstance.getTable("quick_search_index")).isNotNull();
      assertThat(qInstance.getTable("quick_search_index").getBackendName()).isEqualTo(BACKEND_NAME);
      assertThat(qInstance.getTable("quick_search_index").getPrimaryKeyField()).isEqualTo("id");

      assertThat(qInstance.getTable("quick_search_index_run")).isNotNull();
      assertThat(qInstance.getTable("quick_search_index_run").getBackendName()).isEqualTo(BACKEND_NAME);
      assertThat(qInstance.getTable("quick_search_index_run").getPrimaryKeyField()).isEqualTo("id");
   }



   /***************************************************************************
    ** Test that tableNamePrefix is applied to operational table names.
    ***************************************************************************/
   @Test
   void testProduce_tableNamePrefixApplied() throws QException
   {
      QInstance qInstance = buildQInstance();
      QContext.init(qInstance, new QSession());

      QuickSearchQBitConfig config = buildValidConfig()
         .withTableNamePrefix("myApp_");

      QuickSearchQBitProducer producer = new QuickSearchQBitProducer()
         .withConfig(config);

      producer.produce(qInstance);

      assertThat(qInstance.getTable("my_app_quick_search_index")).isNotNull();
      assertThat(qInstance.getTable("my_app_quick_search_index_run")).isNotNull();
      assertThat(qInstance.getProcess("myApp_" + QuickSearchQBitProducer.BASEPULL_PROCESS_NAME)).isNotNull();
      assertThat(qInstance.getProcess("myApp_" + QuickSearchQBitProducer.FULL_REINDEX_PROCESS_NAME)).isNotNull();
      assertThat(qInstance.getProcess("myApp_" + QuickSearchQBitProducer.RECONCILE_PROCESS_NAME)).isNotNull();
   }



   /***************************************************************************
    ** Test annotation discovery extracts correct field names and weights.
    ***************************************************************************/
   @Test
   void testAnnotationDiscovery_fieldWeightsAndLabels() throws QException
   {
      QInstance qInstance = buildQInstance();
      QContext.init(qInstance, new QSession());

      QuickSearchQBitProducer producer = new QuickSearchQBitProducer()
         .withConfig(buildValidConfig());

      List<QuickSearchableTableConfig> discovered = producer.discoverSearchableTables(qInstance);

      assertThat(discovered).hasSize(1);
      QuickSearchableTableConfig personConfig = discovered.get(0);

      assertThat(personConfig.getTableName()).isEqualTo("person");
      assertThat(personConfig.getPrimaryKeyField()).isEqualTo("id");
      assertThat(personConfig.getBasepullIntervalMinutes()).isEqualTo(10);
      assertThat(personConfig.getBasepullTimestampField()).isEqualTo("modifyDate");
      assertThat(personConfig.getEnabledByDefault()).isTrue();

      assertThat(personConfig.getSearchableFields())
         .containsExactly("firstName", "lastName", "email");

      assertThat(personConfig.getFieldWeights())
         .containsEntry("firstName", 3)
         .containsEntry("lastName", 2)
         .containsEntry("email", 1);

      assertThat(personConfig.getFieldIncludeLabels())
         .containsEntry("firstName", true)
         .containsEntry("lastName", false)
         .containsEntry("email", false);
   }



   /***************************************************************************
    ** Test annotation discovery falls back to fields() array when no
    ** @QuickSearchField annotations are found.
    ***************************************************************************/
   @Test
   void testAnnotationDiscovery_fieldsArrayFallback() throws QException
   {
      QInstance qInstance = buildQInstance();
      addOrderTable(qInstance);
      QContext.init(qInstance, new QSession());

      QuickSearchQBitConfig config = buildValidConfig()
         .withSearchableEntityClasses(List.of(OrderEntity.class));

      QuickSearchQBitProducer producer = new QuickSearchQBitProducer()
         .withConfig(config);

      List<QuickSearchableTableConfig> discovered = producer.discoverSearchableTables(qInstance);

      assertThat(discovered).hasSize(1);
      QuickSearchableTableConfig orderConfig = discovered.get(0);

      assertThat(orderConfig.getTableName()).isEqualTo("order");
      assertThat(orderConfig.getSearchableFields())
         .containsExactly("orderNumber", "customerName");
      assertThat(orderConfig.getFieldWeights())
         .containsEntry("orderNumber", 1)
         .containsEntry("customerName", 1);
      assertThat(orderConfig.getBasepullIntervalMinutes()).isEqualTo(15);
   }



   /***************************************************************************
    ** Test that unannotated classes are skipped during discovery.
    ***************************************************************************/
   @Test
   void testAnnotationDiscovery_unannotatedClassSkipped() throws QException
   {
      QInstance qInstance = buildQInstance();
      QContext.init(qInstance, new QSession());

      QuickSearchQBitConfig config = buildValidConfig()
         .withSearchableEntityClasses(List.of(UnannotatedEntity.class));

      QuickSearchQBitProducer producer = new QuickSearchQBitProducer()
         .withConfig(config);

      List<QuickSearchableTableConfig> discovered = producer.discoverSearchableTables(qInstance);

      assertThat(discovered).isEmpty();
   }



   /***************************************************************************
    ** Test that produce registers post-insert/update/delete customizers
    ** on source tables when enableRealTimeIndexing is true.
    ***************************************************************************/
   @Test
   void testProduce_registersRecordChangeListener() throws QException
   {
      QInstance qInstance = buildQInstance();
      QContext.init(qInstance, new QSession());
      new QuickSearchQBitProducer().withConfig(buildValidConfig().withEnableRealTimeIndexing(true)).produce(qInstance);

      assertThat(qInstance.getRecordChangeListeners()).extracting(QCodeReference::getName).contains(QuickSearchRecordChangeListener.class.getName());
      assertThat(qInstance.getTable(SOURCE_TABLE).getCustomizers() == null || qInstance.getTable(SOURCE_TABLE).getCustomizers().isEmpty()).isTrue();
      assertThat(qInstance.getRuntimeServices()).extracting(QCodeReference::getName).contains(QuickSearchRuntimeService.class.getName());
   }



   /***************************************************************************
    ** By default the producer registers the core record-search provider and
    ** gives indexed tables core searchFields from their searchable fields.
    ***************************************************************************/
   @Test
   void testProduce_registersRecordSearchProviderAndSearchFields() throws QException
   {
      QInstance qInstance = buildQInstance();
      QContext.init(qInstance, new QSession());
      new QuickSearchQBitProducer().withConfig(buildValidConfig()).produce(qInstance);

      assertThat(qInstance.getRecordSearchProvider()).isNotNull();
      assertThat(qInstance.getRecordSearchProvider().getName()).isEqualTo(QuickSearchRecordSearchProvider.class.getName());
      assertThat(qInstance.getTable(SOURCE_TABLE).getSearchFields()).containsExactly("firstName", "lastName", "email");
   }



   /***************************************************************************
    ** serveCoreRecordSearch false leaves core search alone.
    ***************************************************************************/
   @Test
   void testProduce_serveCoreRecordSearchOff_noProviderNoSearchFields() throws QException
   {
      QInstance qInstance = buildQInstance();
      QContext.init(qInstance, new QSession());
      new QuickSearchQBitProducer().withConfig(buildValidConfig().withServeCoreRecordSearch(false)).produce(qInstance);

      assertThat(qInstance.getRecordSearchProvider()).isNull();
      assertThat(qInstance.getTable(SOURCE_TABLE).getSearchFields()).isNull();
   }



   /***************************************************************************
    ** searchFields the host set are kept, and a provider the host registered
    ** is not replaced.
    ***************************************************************************/
   @Test
   void testProduce_keepsHostSearchFieldsAndProvider() throws QException
   {
      QInstance qInstance = buildQInstance();
      qInstance.getTable(SOURCE_TABLE).withSearchFields("email");
      QCodeReference hostProvider = new QCodeReference(HostRecordSearchProvider.class);
      qInstance.withRecordSearchProvider(hostProvider);
      QContext.init(qInstance, new QSession());

      new QuickSearchQBitProducer().withConfig(buildValidConfig()).produce(qInstance);

      assertThat(qInstance.getTable(SOURCE_TABLE).getSearchFields()).containsExactly("email");
      assertThat(qInstance.getRecordSearchProvider()).isSameAs(hostProvider);
   }



   /***************************************************************************
    ** Producing twice (same provider already registered) keeps one provider.
    ***************************************************************************/
   @Test
   void testRegisterRecordSearchProvider_idempotent()
   {
      QInstance qInstance = new QInstance();
      QuickSearchQBitProducer.registerRecordSearchProvider(qInstance);
      QuickSearchQBitProducer.registerRecordSearchProvider(qInstance);
      assertThat(qInstance.getRecordSearchProvider().getName()).isEqualTo(QuickSearchRecordSearchProvider.class.getName());
   }



   /***************************************************************************
    ** Hidden and password fields are never indexed; core searchFields only get
    ** visible string or integer fields; a table with none gets no searchFields.
    ***************************************************************************/
   @Test
   void testProduce_searchFieldsAndIndexing_skipHiddenPasswordAndNonText() throws QException
   {
      QInstance qInstance = buildQInstance();
      qInstance.addTable(new QTableMetaData()
         .withName("account")
         .withBackendName(BACKEND_NAME)
         .withPrimaryKeyField("id")
         .withField(new QFieldMetaData("id", QFieldType.INTEGER).withIsEditable(false))
         .withField(new QFieldMetaData("name", QFieldType.STRING))
         .withField(new QFieldMetaData("accountNumber", QFieldType.INTEGER))
         .withField(new QFieldMetaData("secretNote", QFieldType.STRING).withIsHidden(true))
         .withField(new QFieldMetaData("password", QFieldType.PASSWORD))
         .withField(new QFieldMetaData("openedAt", QFieldType.DATE_TIME))
         .withField(new QFieldMetaData("modifyDate", QFieldType.DATE_TIME)));
      qInstance.addTable(new QTableMetaData()
         .withName("event")
         .withBackendName(BACKEND_NAME)
         .withPrimaryKeyField("id")
         .withField(new QFieldMetaData("id", QFieldType.INTEGER).withIsEditable(false))
         .withField(new QFieldMetaData("occurredAt", QFieldType.DATE_TIME))
         .withField(new QFieldMetaData("modifyDate", QFieldType.DATE_TIME)));
      QContext.init(qInstance, new QSession());

      QuickSearchQBitConfig config = buildValidConfig().withSearchableEntityClasses(List.of(AccountEntity.class, EventEntity.class));
      new QuickSearchQBitProducer().withConfig(config).produce(qInstance);

      QuickSearchableTableConfig account = config.getRuntime().getTableConfig("account");
      assertThat(account.getSearchableFields()).containsExactly("name", "accountNumber", "openedAt");
      assertThat(qInstance.getTable("account").getSearchFields()).containsExactly("name", "accountNumber");
      assertThat(qInstance.getTable("event").getSearchFields()).isNull();
   }



   /***************************************************************************
    ** A config-driven table that is not in the instance yet, or whose backend
    ** uses variants, gets no searchFields (and production does not fail).
    ***************************************************************************/
   @Test
   void testDefaultCoreSearchFields_missingTableAndVariantBackend()
   {
      QInstance qInstance = buildQInstance();
      qInstance.addBackend(new QBackendMetaData().withName("variants").withBackendType(MemoryBackendModule.class).withUsesVariants(true));
      qInstance.addTable(new QTableMetaData()
         .withName("variantTable")
         .withBackendName("variants")
         .withPrimaryKeyField("id")
         .withField(new QFieldMetaData("id", QFieldType.INTEGER))
         .withField(new QFieldMetaData("name", QFieldType.STRING)));

      QuickSearchQBitProducer.defaultCoreSearchFields(qInstance, List.of(
         new QuickSearchableTableConfig().withTableName("notThere").withSearchableFields(List.of("name")),
         new QuickSearchableTableConfig().withTableName("variantTable").withSearchableFields(List.of("name")),
         new QuickSearchableTableConfig().withTableName(SOURCE_TABLE).withSearchableFields(List.of("lastName", "nope", "lastName"))));

      assertThat(qInstance.getTable("variantTable").getSearchFields()).isNull();
      assertThat(qInstance.getTable(SOURCE_TABLE).getSearchFields()).containsExactly("lastName");
   }



   /*******************************************************************************
    ** Omit the listener when real-time indexing is disabled.
    ******************************************************************************/
   @Test
   void testProduce_realTimeIndexingDisabled_noListener() throws QException
   {
      QInstance qInstance = buildQInstance();
      QContext.init(qInstance, new QSession());
      new QuickSearchQBitProducer().withConfig(buildValidConfig().withEnableRealTimeIndexing(false)).produce(qInstance);

      assertThat(qInstance.getRecordChangeListeners() == null || qInstance.getRecordChangeListeners().isEmpty()).isTrue();
   }



   /*******************************************************************************
    ** Install indexing processes.
    ******************************************************************************/
   @Test
   void testProduce_createsProcesses() throws QException
   {
      QInstance qInstance = buildQInstance();
      QContext.init(qInstance, new QSession());

      QuickSearchQBitProducer producer = new QuickSearchQBitProducer()
         .withConfig(buildValidConfig());

      producer.produce(qInstance);

      assertThat(qInstance.getProcess(QuickSearchQBitProducer.BASEPULL_PROCESS_NAME)).isNotNull();
      assertThat(qInstance.getProcess(QuickSearchQBitProducer.FULL_REINDEX_PROCESS_NAME)).isNotNull();
      assertThat(qInstance.getProcess(QuickSearchQBitProducer.RECONCILE_PROCESS_NAME)).isNotNull();
   }



   /***************************************************************************
    ** Test that produce creates an admin app in the QInstance.
    ***************************************************************************/
   @Test
   void testProduce_createsAdminApp() throws QException
   {
      QInstance qInstance = buildQInstance();
      QContext.init(qInstance, new QSession());

      QuickSearchQBitProducer producer = new QuickSearchQBitProducer()
         .withConfig(buildValidConfig());

      producer.produce(qInstance);

      assertThat(qInstance.getApp(QuickSearchQBitProducer.APP_NAME)).isNotNull();
      assertThat(qInstance.getApp(QuickSearchQBitProducer.APP_NAME).getLabel())
         .isEqualTo("Quick Search Admin");
   }



   /***************************************************************************
    ** Test that produce populates QuickSearchQBitContext with discovered
    ** tables and config.
    ***************************************************************************/
   @Test
   void testProduce_populatesContext() throws QException
   {
      QInstance qInstance = buildQInstance();
      QContext.init(qInstance, new QSession());

      QuickSearchQBitConfig config = buildValidConfig();

      QuickSearchQBitProducer producer = new QuickSearchQBitProducer()
         .withConfig(config);

      producer.produce(qInstance);

      assertThat(QuickSearchQBitContext.getConfig()).isSameAs(config);
      assertThat(QuickSearchQBitContext.getDiscoveredTables()).isNotNull();
      assertThat(QuickSearchQBitContext.getDiscoveredTables()).hasSize(1);
      assertThat(QuickSearchQBitContext.getDiscoveredTables().get(0).getTableName()).isEqualTo("person");
   }



   /***************************************************************************
    ** Test that validation failure throws an exception with all error messages.
    ***************************************************************************/
   @Test
   void testProduce_validationFailure_throwsWithMessages()
   {
      QInstance qInstance = buildQInstance();
      QContext.init(qInstance, new QSession());

      QuickSearchQBitConfig config = new QuickSearchQBitConfig();

      QuickSearchQBitProducer producer = new QuickSearchQBitProducer()
         .withConfig(config);

      assertThatThrownBy(() -> producer.produce(qInstance))
         .isInstanceOf(QException.class)
         .hasMessageContaining("validation failed")
         .hasMessageContaining("backendName is required");
   }



   /***************************************************************************
    ** Test the fluent withConfig setter returns this.
    ***************************************************************************/
   @Test
   void testFluentSetter_returnsThis()
   {
      QuickSearchQBitProducer producer = new QuickSearchQBitProducer();
      QuickSearchQBitConfig config = new QuickSearchQBitConfig();

      assertThat(producer.withConfig(config)).isSameAs(producer);
      assertThat(producer.getConfig()).isSameAs(config);
   }



   /***************************************************************************
    ** Test that the operational tables have all expected fields from the
    ** QuickSearchIndex and QuickSearchIndexRun entities.
    ***************************************************************************/
   @Test
   void testProduce_operationalTableFields() throws QException
   {
      QInstance qInstance = buildQInstance();
      QContext.init(qInstance, new QSession());

      QuickSearchQBitProducer producer = new QuickSearchQBitProducer()
         .withConfig(buildValidConfig());

      producer.produce(qInstance);

      QTableMetaData indexTable = qInstance.getTable("quick_search_index");
      assertThat(indexTable.getFields()).containsKey("id");
      assertThat(indexTable.getFields()).containsKey("tableName");
      assertThat(indexTable.getFields()).containsKey("enabled");
      assertThat(indexTable.getFields()).containsKey("basepullIntervalMinutes");
      assertThat(indexTable.getFields()).containsKey("basepullTimestampField");
      assertThat(indexTable.getFields()).containsKey("searchableFieldsJson");
      assertThat(indexTable.getFields()).containsKey("lastBasepullTime");
      assertThat(indexTable.getFields()).containsKey("lastFullReindexTime");
      assertThat(indexTable.getFields()).containsKey("recordCount");
      assertThat(indexTable.getFields()).containsKey("status");
      assertThat(indexTable.getFields()).containsKey("createDate");
      assertThat(indexTable.getFields()).containsKey("modifyDate");

      QTableMetaData indexRunTable = qInstance.getTable("quick_search_index_run");
      assertThat(indexRunTable.getFields()).containsKey("id");
      assertThat(indexRunTable.getFields()).containsKey("quickSearchIndexId");
      assertThat(indexRunTable.getFields()).containsKey("runType");
      assertThat(indexRunTable.getFields()).containsKey("status");
      assertThat(indexRunTable.getFields()).containsKey("startTime");
      assertThat(indexRunTable.getFields()).containsKey("endTime");
      assertThat(indexRunTable.getFields()).containsKey("recordsProcessed");
      assertThat(indexRunTable.getFields()).containsKey("recordsIndexed");
      assertThat(indexRunTable.getFields()).containsKey("errorCount");
      assertThat(indexRunTable.getFields()).containsKey("errorMessage");
      assertThat(indexRunTable.getFields()).containsKey("createDate");
      assertThat(indexRunTable.getFields()).containsKey("modifyDate");
   }



   /***************************************************************************
    ** Test that config-driven-only produce discovers tables from
    ** searchableTables config.
    ***************************************************************************/
   @Test
   void testProduce_configDrivenOnly_discoversTable() throws QException
   {
      QInstance qInstance = buildQInstance();
      QContext.init(qInstance, new QSession());

      QuickSearchQBitConfig config = new QuickSearchQBitConfig()
         .withStartupMode(QuickSearchStartupMode.DEGRADED)
         .withBackendName(BACKEND_NAME)
         .withOpensearchHost("localhost")
         .withOpensearchPort(9200)
         .withOpensearchIndexName("test-config-driven")
         .withSearchableTable(SOURCE_TABLE, List.of(
            new SearchableFieldConfig("firstName").withWeight(2),
            new SearchableFieldConfig("lastName"),
            new SearchableFieldConfig("email").withWeight(3)));

      QuickSearchQBitProducer producer = new QuickSearchQBitProducer()
         .withConfig(config);

      producer.produce(qInstance);

      assertThat(QuickSearchQBitContext.getDiscoveredTables()).hasSize(1);
      assertThat(QuickSearchQBitContext.getDiscoveredTables().get(0).getTableName()).isEqualTo(SOURCE_TABLE);
      assertThat(QuickSearchQBitContext.getDiscoveredTables().get(0).getSearchableFields())
         .containsExactly("firstName", "lastName", "email");
   }



   /***************************************************************************
    ** Test that config-driven tables register customizers on source tables.
    ***************************************************************************/
   @Test
   void testProduce_registersQBitMetaDataWithRealVersion() throws QException
   {
      QInstance qInstance = buildQInstance();
      QContext.init(qInstance, new QSession());
      QuickSearchQBitConfig config = buildValidConfig();
      new QuickSearchQBitProducer().withConfig(config).produce(qInstance);

      assertThat(qInstance.getQBits()).hasSize(1);
      var qBit = qInstance.getQBits().values().iterator().next();
      assertThat(qBit.getGroupId()).isEqualTo("com.kingsrook.qbits");
      assertThat(qBit.getArtifactId()).isEqualTo("quick-search");
      assertThat(qBit.getVersion()).isNotEqualTo("unknown").doesNotContain("${");
      assertThat(qBit.getConfig()).isSameAs(config);
      assertThat(config.getRuntime()).isNotNull();
      assertThat(QuickSearchRuntime.get()).isSameAs(config.getRuntime());

      assertThat(qInstance.getTable("quick_search_index").getSourceQBitName()).isEqualTo(qBit.getName());
      assertThat(qInstance.getProcess(QuickSearchQBitProducer.BASEPULL_PROCESS_NAME).getSourceQBitName()).isEqualTo(qBit.getName());
      assertThat(qInstance.getTable("quick_search_failed_event")).isNotNull();
   }



   /*******************************************************************************
    ** Apply permission rules and the unique key.
    ******************************************************************************/
   @Test
   void testProduce_permissionRulesAndUniqueKey() throws QException
   {
      QInstance qInstance = buildQInstance();
      QContext.init(qInstance, new QSession());
      new QuickSearchQBitProducer().withConfig(buildValidConfig()).produce(qInstance);

      assertThat(qInstance.getProcess(QuickSearchQBitProducer.FULL_REINDEX_PROCESS_NAME).getPermissionRules().getLevel()).isEqualTo(PermissionLevel.HAS_ACCESS_PERMISSION);
      assertThat(qInstance.getProcess(QuickSearchQBitProducer.FULL_REINDEX_PROCESS_NAME).getPermissionRules().getPermissionBaseName()).isEqualTo("quick_search_admin");
      assertThat(qInstance.getApp(QuickSearchQBitProducer.APP_NAME).getPermissionRules().getLevel()).isEqualTo(PermissionLevel.HAS_ACCESS_PERMISSION);
      assertThat(qInstance.getTable("quick_search_index").getPermissionRules().getLevel()).isEqualTo(PermissionLevel.READ_WRITE_PERMISSIONS);
      assertThat(qInstance.getTable("quick_search_index").getUniqueKeys()).anyMatch(uk -> uk.getFieldNames().equals(List.of("tableName")));
   }



   /*******************************************************************************
    ** Schedule work when the host supplies a scheduler.
    ******************************************************************************/
   @Test
   void testProduce_schedulesWhenSchedulerConfigured() throws QException
   {
      QInstance qInstance = buildQInstance();
      qInstance.addScheduler(new QuartzSchedulerMetaData().withName("sched"));
      QContext.init(qInstance, new QSession());
      new QuickSearchQBitProducer().withConfig(buildValidConfig().withSchedulerName("sched").withBasepullRepeatSeconds(120).withReconcileCronExpression("0 0 3 * * ?").withReconcileCronTimeZoneId("America/Chicago")).produce(qInstance);

      assertThat(qInstance.getProcess(QuickSearchQBitProducer.BASEPULL_PROCESS_NAME).getSchedule().getSchedulerName()).isEqualTo("sched");
      assertThat(qInstance.getProcess(QuickSearchQBitProducer.BASEPULL_PROCESS_NAME).getSchedule().getRepeatSeconds()).isEqualTo(120);
      assertThat(qInstance.getProcess(QuickSearchQBitProducer.RECONCILE_PROCESS_NAME).getSchedule().getCronExpression()).isEqualTo("0 0 3 * * ?");
      assertThat(qInstance.getProcess(QuickSearchQBitProducer.RECONCILE_PROCESS_NAME).getSchedule().getCronTimeZoneId()).isEqualTo("America/Chicago");
      assertThat(qInstance.getProcess(QuickSearchQBitProducer.FULL_REINDEX_PROCESS_NAME).getSchedule()).isNull();
   }



   /*******************************************************************************
    ** A reconcile cron without a time zone used to pass produce() and then fail
    ** QQQ's instance validation at startup; now produce() rejects it.
    *******************************************************************************/
   @Test
   void testProduce_cronWithoutTimeZone_failsProduce()
   {
      QInstance qInstance = buildQInstance();
      qInstance.addScheduler(new QuartzSchedulerMetaData().withName("sched"));
      QContext.init(qInstance, new QSession());

      assertThatThrownBy(() -> new QuickSearchQBitProducer().withConfig(buildValidConfig().withSchedulerName("sched").withReconcileCronExpression("0 0 3 * * ?")).produce(qInstance))
         .isInstanceOf(QException.class)
         .hasMessageContaining("reconcileCronExpression requires reconcileCronTimeZoneId");
   }



   /*******************************************************************************
    ** Keep processes unscheduled without a scheduler.
    ******************************************************************************/
   @Test
   void testProduce_noScheduler_processesUnscheduled() throws QException
   {
      QInstance qInstance = buildQInstance();
      QContext.init(qInstance, new QSession());
      new QuickSearchQBitProducer().withConfig(buildValidConfig()).produce(qInstance);
      assertThat(qInstance.getProcess(QuickSearchQBitProducer.BASEPULL_PROCESS_NAME).getSchedule()).isNull();
   }



   /*******************************************************************************
    ** Register only the requested processes.
    ******************************************************************************/
   @Test
   void testProduce_flagsControlProcessRegistration() throws QException
   {
      QInstance qInstance = buildQInstance();
      QContext.init(qInstance, new QSession());
      new QuickSearchQBitProducer().withConfig(buildValidConfig().withEnableBasepullProcess(false)).produce(qInstance);
      assertThat(qInstance.getProcess(QuickSearchQBitProducer.BASEPULL_PROCESS_NAME)).isNull();
      assertThat(qInstance.getProcess(QuickSearchQBitProducer.FULL_REINDEX_PROCESS_NAME)).isNotNull();
      assertThat(qInstance.getProcess(QuickSearchQBitProducer.RECONCILE_PROCESS_NAME)).isNotNull();
   }



   /*******************************************************************************
    ** Reject an unreachable cluster in fail-fast mode.
    ******************************************************************************/
   @Test
   void testProduce_failFast_unreachableCluster_throws()
   {
      QInstance qInstance = buildQInstance();
      QContext.init(qInstance, new QSession());
      QuickSearchQBitConfig config = buildValidConfig().withStartupMode(QuickSearchStartupMode.FAIL_FAST).withOpensearchHost("127.0.0.1").withOpensearchPort(1);
      assertThatThrownBy(() -> new QuickSearchQBitProducer().withConfig(config).produce(qInstance))
         .isInstanceOf(QException.class)
         .hasMessageContaining("startupMode=DEGRADED");
   }



   /*******************************************************************************
    ** Reject an annotation that names a missing field.
    ******************************************************************************/
   @Test
   void testProduce_annotationFieldMissing_throws()
   {
      QInstance qInstance = buildQInstance();
      QContext.init(qInstance, new QSession());
      QuickSearchQBitConfig config = buildValidConfig().withSearchableEntityClasses(List.of(BadFieldEntity.class));
      assertThatThrownBy(() -> new QuickSearchQBitProducer().withConfig(config).produce(qInstance))
         .isInstanceOf(QException.class)
         .hasMessageContaining("[nope]");
   }



   /*******************************************************************************
    ** Report disabled when no configuration exists.
    ******************************************************************************/
   @Test
   void testIsEnabled_falseWithoutConfig()
   {
      assertThat(new QuickSearchQBitProducer().isEnabled()).isFalse();
      assertThat(new QuickSearchQBitProducer().withConfig(buildValidConfig()).isEnabled()).isTrue();
   }



   /*******************************************************************************
    ** Require configuration before producing metadata.
    ******************************************************************************/
   @Test
   void testProduce_withoutConfig_throws()
   {
      QInstance qInstance = buildQInstance();
      assertThatThrownBy(() -> new QuickSearchQBitProducer().produce(qInstance)).isInstanceOf(QException.class).hasMessageContaining("no config");
   }



   /*******************************************************************************
    ** Combine annotation and explicit table configuration.
    ******************************************************************************/
   @Test
   void testProduce_mixedMode_bothSourcesMerged() throws QException
   {
      QInstance qInstance = buildQInstance();
      addOrderTable(qInstance);
      QContext.init(qInstance, new QSession());

      QuickSearchQBitConfig config = buildValidConfig()
         .withSearchableTable("order", List.of(
            new SearchableFieldConfig("orderNumber").withWeight(2),
            new SearchableFieldConfig("customerName")));

      QuickSearchQBitProducer producer = new QuickSearchQBitProducer()
         .withConfig(config);

      producer.produce(qInstance);

      assertThat(QuickSearchQBitContext.getDiscoveredTables()).hasSize(2);
      assertThat(QuickSearchQBitContext.getDiscoveredTables())
         .extracting(QuickSearchableTableConfig::getTableName)
         .containsExactlyInAnyOrder("person", "order");
   }



   /***************************************************************************
    ** Test that duplicate table name across annotation and config-driven
    ** sources throws an exception.
    ***************************************************************************/
   @Test
   void testProduce_duplicateTableName_throws()
   {
      QInstance qInstance = buildQInstance();
      QContext.init(qInstance, new QSession());

      QuickSearchQBitConfig config = buildValidConfig()
         .withSearchableTable(SOURCE_TABLE, List.of(
            new SearchableFieldConfig("firstName")));

      QuickSearchQBitProducer producer = new QuickSearchQBitProducer()
         .withConfig(config);

      assertThatThrownBy(() -> producer.produce(qInstance))
         .isInstanceOf(QException.class)
         .hasMessageContaining("Duplicate table name")
         .hasMessageContaining(SOURCE_TABLE);
   }



   /***************************************************************************
    ** Test that config-driven table with null basepullIntervalMinutes
    ** inherits the default from config.
    ***************************************************************************/
   @Test
   void testProduce_configDriven_defaultsApplied() throws QException
   {
      QInstance qInstance = buildQInstance();
      QContext.init(qInstance, new QSession());

      QuickSearchQBitConfig config = new QuickSearchQBitConfig()
         .withStartupMode(QuickSearchStartupMode.DEGRADED)
         .withBackendName(BACKEND_NAME)
         .withOpensearchHost("localhost")
         .withOpensearchPort(9200)
         .withOpensearchIndexName("test-config-driven")
         .withDefaultBasepullIntervalMinutes(7)
         .withSearchableTable(SOURCE_TABLE, List.of(new SearchableFieldConfig("firstName")));

      QuickSearchQBitProducer producer = new QuickSearchQBitProducer()
         .withConfig(config);

      producer.produce(qInstance);

      QuickSearchableTableConfig tableConfig = QuickSearchQBitContext.getDiscoveredTables().get(0);
      assertThat(tableConfig.getBasepullIntervalMinutes()).isEqualTo(7);
      assertThat(tableConfig.getBasepullTimestampField()).isEqualTo("modifyDate");
      assertThat(tableConfig.getEnabledByDefault()).isTrue();
   }



   /***************************************************************************
    ** Test that config-driven table with explicit basepullIntervalMinutes
    ** preserves it (does not override with default).
    ***************************************************************************/
   @Test
   void testProduce_configDriven_explicitIntervalPreserved() throws QException
   {
      QInstance qInstance = buildQInstance();
      QContext.init(qInstance, new QSession());

      QuickSearchQBitConfig config = new QuickSearchQBitConfig()
         .withStartupMode(QuickSearchStartupMode.DEGRADED)
         .withBackendName(BACKEND_NAME)
         .withOpensearchHost("localhost")
         .withOpensearchPort(9200)
         .withOpensearchIndexName("test-config-driven")
         .withDefaultBasepullIntervalMinutes(5)
         .withSearchableTable(new SearchableTableConfig(SOURCE_TABLE,
            List.of(new SearchableFieldConfig("firstName")))
            .withBasepullIntervalMinutes(30));

      QuickSearchQBitProducer producer = new QuickSearchQBitProducer()
         .withConfig(config);

      producer.produce(qInstance);

      QuickSearchableTableConfig tableConfig = QuickSearchQBitContext.getDiscoveredTables().get(0);
      assertThat(tableConfig.getBasepullIntervalMinutes()).isEqualTo(30);
   }



   /***************************************************************************
    ** Test that config-driven table resolves primaryKeyField from QInstance
    ** table metadata.
    ***************************************************************************/
   @Test
   void testProduce_configDriven_primaryKeyFromQInstance() throws QException
   {
      QInstance qInstance = buildQInstance();
      QContext.init(qInstance, new QSession());

      QuickSearchQBitConfig config = new QuickSearchQBitConfig()
         .withStartupMode(QuickSearchStartupMode.DEGRADED)
         .withBackendName(BACKEND_NAME)
         .withOpensearchHost("localhost")
         .withOpensearchPort(9200)
         .withOpensearchIndexName("test-config-driven")
         .withSearchableTable(SOURCE_TABLE, List.of(new SearchableFieldConfig("firstName")));

      QuickSearchQBitProducer producer = new QuickSearchQBitProducer()
         .withConfig(config);

      producer.produce(qInstance);

      QuickSearchableTableConfig tableConfig = QuickSearchQBitContext.getDiscoveredTables().get(0);
      assertThat(tableConfig.getPrimaryKeyField()).isEqualTo("id");
   }



   /***************************************************************************
    ** Test that config-driven table for a table not in QInstance falls back
    ** to "id" as primary key.
    ***************************************************************************/
   @Test
   void testProduce_configDriven_primaryKeyFallbackToId() throws QException
   {
      QInstance qInstance = buildQInstance();
      QContext.init(qInstance, new QSession());

      QuickSearchQBitConfig config = new QuickSearchQBitConfig()
         .withStartupMode(QuickSearchStartupMode.DEGRADED)
         .withBackendName(BACKEND_NAME)
         .withOpensearchHost("localhost")
         .withOpensearchPort(9200)
         .withOpensearchIndexName("test-config-driven")
         .withEnableRealTimeIndexing(false)
         .withSearchableTable("unknownTable", List.of(new SearchableFieldConfig("name")));

      QuickSearchQBitProducer producer = new QuickSearchQBitProducer()
         .withConfig(config);

      producer.produce(qInstance);

      ////////////////////////////////////////////////////////////////////////
      // a table not in the instance is only a code default: it is never    //
      // primed into the records, so it is not among the effective tables   //
      ////////////////////////////////////////////////////////////////////////
      QuickSearchableTableConfig tableConfig = config.getRuntime().getCodeTables().get(0);
      assertThat(tableConfig.getPrimaryKeyField()).isEqualTo("id");
      assertThat(QuickSearchQBitContext.getDiscoveredTables()).isEmpty();
   }



   /***************************************************************************
    ** Test that config-driven table transfers recordLabelFormat and
    ** recordLabelFields to QuickSearchableTableConfig.
    ***************************************************************************/
   @Test
   void testProduce_configDriven_recordLabelFormatTransferred() throws QException
   {
      QInstance qInstance = buildQInstance();
      QContext.init(qInstance, new QSession());

      QuickSearchQBitConfig config = new QuickSearchQBitConfig()
         .withStartupMode(QuickSearchStartupMode.DEGRADED)
         .withBackendName(BACKEND_NAME)
         .withOpensearchHost("localhost")
         .withOpensearchPort(9200)
         .withOpensearchIndexName("test-config-driven")
         .withSearchableTable(new SearchableTableConfig(SOURCE_TABLE,
            List.of(new SearchableFieldConfig("firstName"), new SearchableFieldConfig("lastName")))
            .withRecordLabelFormat("%s %s", "firstName", "lastName"));

      QuickSearchQBitProducer producer = new QuickSearchQBitProducer()
         .withConfig(config);

      producer.produce(qInstance);

      QuickSearchableTableConfig tableConfig = QuickSearchQBitContext.getDiscoveredTables().get(0);
      assertThat(tableConfig.getRecordLabelFormat()).isEqualTo("%s %s");
      assertThat(tableConfig.getRecordLabelFields()).containsExactly("firstName", "lastName");
   }



   /***************************************************************************
    ** Test that config-driven field weights and includeLabels are mapped
    ** correctly to QuickSearchableTableConfig maps.
    ***************************************************************************/
   @Test
   void testProduce_configDriven_fieldWeightsAndLabelsMapped() throws QException
   {
      QInstance qInstance = buildQInstance();
      QContext.init(qInstance, new QSession());

      QuickSearchQBitConfig config = new QuickSearchQBitConfig()
         .withStartupMode(QuickSearchStartupMode.DEGRADED)
         .withBackendName(BACKEND_NAME)
         .withOpensearchHost("localhost")
         .withOpensearchPort(9200)
         .withOpensearchIndexName("test-config-driven")
         .withSearchableTable(SOURCE_TABLE, List.of(
            new SearchableFieldConfig("firstName").withWeight(3).withIncludeLabel(true),
            new SearchableFieldConfig("lastName").withWeight(2),
            new SearchableFieldConfig("email")));

      QuickSearchQBitProducer producer = new QuickSearchQBitProducer()
         .withConfig(config);

      producer.produce(qInstance);

      QuickSearchableTableConfig tableConfig = QuickSearchQBitContext.getDiscoveredTables().get(0);
      assertThat(tableConfig.getFieldWeights())
         .containsEntry("firstName", 3)
         .containsEntry("lastName", 2)
         .containsEntry("email", 1);
      assertThat(tableConfig.getFieldIncludeLabels())
         .containsEntry("firstName", true)
         .containsEntry("lastName", false)
         .containsEntry("email", false);
   }



   /***************************************************************************
    ** A table without its basepull timestamp field gets the same startup
    ** warning, once, whether it is annotated or config-driven; a config-driven
    ** table that sets the field to null has opted out and is not warned about.
    ***************************************************************************/
   @Test
   void testProduce_missingTimestampField_warnsOncePerTableForBothSources() throws QException
   {
      QInstance qInstance = buildQInstance();
      addTableWithoutTimestamp(qInstance, "tag");
      addTableWithoutTimestamp(qInstance, "note");
      addTableWithoutTimestamp(qInstance, "memo");
      QContext.init(qInstance, new QSession());

      QuickSearchQBitConfig config = buildValidConfig()
         .withSearchableEntityClasses(List.of(TagEntity.class))
         .withSearchableTable("note", List.of(new SearchableFieldConfig("body")))
         .withSearchableTable(new SearchableTableConfig("memo", List.of(new SearchableFieldConfig("body"))).withBasepullTimestampField(null));

      QCollectingLogger collectingLogger = QLogger.activateCollectingLoggerForClass(QuickSearchQBitProducer.class);
      try
      {
         new QuickSearchQBitProducer().withConfig(config).produce(qInstance);
      }
      finally
      {
         QLogger.deactivateCollectingLoggerForClass(QuickSearchQBitProducer.class);
      }

      List<JSONObject> warnings = new ArrayList<>();
      for(CollectedLogMessage message : collectingLogger.getCollectedMessages())
      {
         if(Level.WARN.equals(message.getLevel()) && message.getMessage().contains("incremental basepull is disabled"))
         {
            warnings.add(message.getMessageAsJSONObject());
         }
      }

      assertThat(warnings).extracting(w -> w.getString("tableName")).containsExactly("tag", "note");
      assertThat(warnings).extracting(w -> w.getString("timestampField")).containsOnly("modifyDate");
      assertThat(warnings).extracting(w -> w.getString("message")).containsOnly(warnings.get(0).getString("message"));
      assertThat(QuickSearchRuntime.get().getDiscoveredTables()).allSatisfy(t -> assertThat(t.getBasepullTimestampField()).isNull());
   }



   /***************************************************************************
    ** Add a table with an id and a body field, but no modifyDate.
    ***************************************************************************/
   private void addTableWithoutTimestamp(QInstance qInstance, String tableName)
   {
      qInstance.addTable(new QTableMetaData()
         .withName(tableName)
         .withBackendName(BACKEND_NAME)
         .withPrimaryKeyField("id")
         .withField(new QFieldMetaData("id", QFieldType.INTEGER).withIsEditable(false))
         .withField(new QFieldMetaData("body", QFieldType.STRING)));
   }



   /***************************************************************************
    ** Build a base QInstance with a memory backend and source tables.
    ***************************************************************************/
   private QInstance buildQInstance()
   {
      QInstance qInstance = new QInstance();

      qInstance.addBackend(new QBackendMetaData()
         .withName(BACKEND_NAME)
         .withBackendType(MemoryBackendModule.class));

      qInstance.withInstanceDefaultAuthentication(new QAuthenticationMetaData()
         .withName("anonymous")
         .withType(QAuthenticationType.FULLY_ANONYMOUS));

      qInstance.addTable(new QTableMetaData()
         .withName(SOURCE_TABLE)
         .withBackendName(BACKEND_NAME)
         .withPrimaryKeyField("id")
         .withField(new QFieldMetaData("id", QFieldType.INTEGER).withIsEditable(false))
         .withField(new QFieldMetaData("firstName", QFieldType.STRING))
         .withField(new QFieldMetaData("lastName", QFieldType.STRING))
         .withField(new QFieldMetaData("email", QFieldType.STRING))
         .withField(new QFieldMetaData("modifyDate", QFieldType.DATE_TIME)));

      return (qInstance);
   }



   /***************************************************************************
    ** Add an order table to the QInstance.
    ***************************************************************************/
   private void addOrderTable(QInstance qInstance)
   {
      qInstance.addTable(new QTableMetaData()
         .withName("order")
         .withBackendName(BACKEND_NAME)
         .withPrimaryKeyField("id")
         .withField(new QFieldMetaData("id", QFieldType.INTEGER).withIsEditable(false))
         .withField(new QFieldMetaData("orderNumber", QFieldType.STRING))
         .withField(new QFieldMetaData("customerName", QFieldType.STRING))
         .withField(new QFieldMetaData("modifyDate", QFieldType.DATE_TIME)));
   }



   /***************************************************************************
    ** Build a valid QuickSearchQBitConfig for testing.
    ***************************************************************************/
   private QuickSearchQBitConfig buildValidConfig()
   {
      return new QuickSearchQBitConfig()
         .withStartupMode(QuickSearchStartupMode.DEGRADED)
         .withBackendName(BACKEND_NAME)
         .withOpensearchHost("localhost")
         .withOpensearchPort(9200)
         .withOpensearchIndexName("test-quick-search")
         .withSearchableEntityClasses(List.of(PersonEntity.class));
   }



   /***************************************************************************
    ** A record search provider a host registered itself.
    ***************************************************************************/
   public static class HostRecordSearchProvider implements RecordSearchProviderInterface
   {
      @Override
      public boolean claimsTable(QTableMetaData table)
      {
         return (false);
      }



      @Override
      public RecordSearchOutput search(RecordSearchInput input)
      {
         return (new RecordSearchOutput());
      }
   }

}
