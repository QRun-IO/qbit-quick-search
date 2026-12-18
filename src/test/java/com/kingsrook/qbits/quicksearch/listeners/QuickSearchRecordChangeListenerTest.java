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

package com.kingsrook.qbits.quicksearch.listeners;


import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import com.kingsrook.qbits.quicksearch.BaseQuickSearchTest;
import com.kingsrook.qbits.quicksearch.MissingLibraryTransportCustomizer;
import com.kingsrook.qbits.quicksearch.QuickSearchQBitConfig;
import com.kingsrook.qbits.quicksearch.QuickSearchQBitContext;
import com.kingsrook.qbits.quicksearch.QuickSearchRuntime;
import com.kingsrook.qbits.quicksearch.QuickSearchableTableConfig;
import com.kingsrook.qbits.quicksearch.model.QuickSearchFailedEvent;
import com.kingsrook.qbits.quicksearch.model.QuickSearchIndex;
import com.kingsrook.qbits.quicksearch.processes.AbstractIndexingStep;
import com.kingsrook.qbits.quicksearch.publisher.IndexEvent;
import com.kingsrook.qbits.quicksearch.publisher.IndexEventAction;
import com.kingsrook.qbits.quicksearch.publisher.IndexEventPublisher;
import com.kingsrook.qqq.backend.core.actions.QBackendTransaction;
import com.kingsrook.qqq.backend.core.actions.ai.AiFieldMetaData;
import com.kingsrook.qqq.backend.core.actions.tables.DeleteAction;
import com.kingsrook.qqq.backend.core.actions.tables.InsertAction;
import com.kingsrook.qqq.backend.core.actions.tables.QueryAction;
import com.kingsrook.qqq.backend.core.actions.tables.UpdateAction;
import com.kingsrook.qqq.backend.core.actions.tables.listeners.RecordChangeEvent;
import com.kingsrook.qqq.backend.core.actions.tables.listeners.RecordChangeType;
import com.kingsrook.qqq.backend.core.context.QContext;
import com.kingsrook.qqq.backend.core.exceptions.QException;
import com.kingsrook.qqq.backend.core.logging.QCollectingLogger;
import com.kingsrook.qqq.backend.core.logging.QLogger;
import com.kingsrook.qqq.backend.core.model.actions.tables.delete.DeleteInput;
import com.kingsrook.qqq.backend.core.model.actions.tables.insert.InsertInput;
import com.kingsrook.qqq.backend.core.model.actions.tables.query.QueryInput;
import com.kingsrook.qqq.backend.core.model.actions.tables.update.UpdateInput;
import com.kingsrook.qqq.backend.core.model.data.QRecord;
import com.kingsrook.qqq.backend.core.model.metadata.QInstance;
import com.kingsrook.qqq.backend.core.model.metadata.code.QCodeReference;
import com.kingsrook.qqq.backend.core.model.metadata.fields.QFieldMetaData;
import com.kingsrook.qqq.backend.core.model.metadata.fields.QFieldType;
import com.kingsrook.qqq.backend.core.model.metadata.possiblevalues.QPossibleValueSource;
import com.kingsrook.qqq.backend.core.model.metadata.qbits.QBitMetaData;
import com.kingsrook.qqq.backend.core.model.metadata.security.DataClassification;
import com.kingsrook.qqq.backend.core.model.metadata.tables.QTableMetaData;
import com.kingsrook.qqq.backend.core.model.session.QSession;
import org.apache.logging.log4j.Level;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedConstruction;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;


/*******************************************************************************
 ** Unit test for QuickSearchRecordChangeListener against the memory backend.
 *******************************************************************************/
class QuickSearchRecordChangeListenerTest extends BaseQuickSearchTest
{
   private static final String COMPANY_TABLE = "company";

   private IndexEventPublisher publisher;
   private QuickSearchRuntime  runtime;



   /*******************************************************************************
    ** Prepare a listener and test publisher.
    ******************************************************************************/
   @BeforeEach
   void setUpListener()
   {
      QuickSearchQBitContext.clear();
      publisher = mock(IndexEventPublisher.class);

      QuickSearchQBitConfig config = new QuickSearchQBitConfig()
         .withBackendName(TEST_BACKEND_NAME)
         .withOpensearchHost("localhost")
         .withOpensearchPort(9200)
         .withOpensearchIndexName("test")
         .withIndexEventPublisher(publisher);

      runtime = new QuickSearchRuntime(config);
      runtime.setDiscoveredTables(List.of(new QuickSearchableTableConfig()
         .withTableName(TEST_ENTITY_TABLE)
         .withPrimaryKeyField("id")
         .withSearchableFields(List.of("name", "description"))));
      config.setRuntime(runtime);

      QInstance qInstance = QContext.getQInstance();

      ///////////////////////////////////////////////////////////////////
      // a foreign key to a company table, through a table PVS, and a  //
      // record label over it, so display values can be asserted      //
      ///////////////////////////////////////////////////////////////////
      qInstance.addTable(new QTableMetaData()
         .withName(COMPANY_TABLE)
         .withBackendName(TEST_BACKEND_NAME)
         .withPrimaryKeyField("id")
         .withRecordLabelFormat("%s")
         .withRecordLabelFields("name")
         .withField(new QFieldMetaData("id", QFieldType.INTEGER).withIsEditable(false))
         .withField(new QFieldMetaData("name", QFieldType.STRING)));
      qInstance.addPossibleValueSource(QPossibleValueSource.newForTable(COMPANY_TABLE));
      qInstance.getTable(TEST_ENTITY_TABLE)
         .withField(new QFieldMetaData("companyId", QFieldType.INTEGER).withPossibleValueSourceName(COMPANY_TABLE))
         .withRecordLabelFormat("%s - %s")
         .withRecordLabelFields("name", "companyId");

      qInstance.addQBit(new QBitMetaData().withGroupId("com.kingsrook.qbits").withArtifactId("quick-search").withVersion("test").withConfig(config));
      qInstance.withRecordChangeListener(new QCodeReference(QuickSearchRecordChangeListener.class));
   }



   /*******************************************************************************
    ** Insert a record through the configured backend.
    ******************************************************************************/
   private Integer insert(String name, QBackendTransaction transaction) throws QException
   {
      InsertInput insertInput = new InsertInput();
      insertInput.setTableName(TEST_ENTITY_TABLE);
      insertInput.setTransaction(transaction);
      insertInput.setRecords(List.of(new QRecord().withValue("name", name).withValue("description", "d")));
      return (new InsertAction().execute(insertInput).getRecords().get(0).getValueInteger("id"));
   }



   /*******************************************************************************
    ** A custom search publisher also receives only allowed values, so it cannot
    ** bypass the document builder's policy by indexing the event record.
    *******************************************************************************/
   @Test
   void testCustomPublisherReceivesNoClassifiedValues() throws QException
   {
      QContext.getQInstance().getTable(TEST_ENTITY_TABLE).getField("description")
         .withSupplementalMetaData(new AiFieldMetaData().withClassification(DataClassification.PHI));
      QContext.getQInstance().getTable(TEST_ENTITY_TABLE).withRecordLabelFields("description").withRecordLabelFormat("%s");
      new InsertAction().execute(new InsertInput(TEST_ENTITY_TABLE).withRecord(new QRecord()
         .withValue("name", "Public widget").withValue("description", "PHI-CANARY-7f3c")));
      ArgumentCaptor<List<IndexEvent>> captor = ArgumentCaptor.forClass(List.class);
      verify(publisher).publishIndexEvents(captor.capture());
      QRecord record = captor.getValue().get(0).getRecord();
      assertThat(record.getValues()).containsEntry("name", "Public widget").doesNotContainKey("description");
      assertThat(record.getDisplayValue("description")).isNull();
      assertThat(record.getRecordLabel()).isNull();
   }



   /*******************************************************************************
    ** Restrict an enabled listener to configured tables.
    ******************************************************************************/
   @Test
   void testAppliesTo_onlyConfiguredTablesWhenEnabled()
   {
      QuickSearchRecordChangeListener listener = new QuickSearchRecordChangeListener();
      assertThat(listener.appliesTo(TEST_ENTITY_TABLE, RecordChangeType.INSERT)).isTrue();
      assertThat(listener.appliesTo(QuickSearchIndex.TABLE_NAME, RecordChangeType.INSERT)).isFalse();

      runtime.getConfig().setEnableRealTimeIndexing(false);
      assertThat(listener.appliesTo(TEST_ENTITY_TABLE, RecordChangeType.INSERT)).isFalse();
   }



   /*******************************************************************************
    ** Publish immediately outside a transaction.
    ******************************************************************************/
   @Test
   void testInsert_withoutTransaction_publishesImmediately() throws QException
   {
      Integer id = insert("widget", null);

      ArgumentCaptor<List<IndexEvent>> captor = ArgumentCaptor.forClass(List.class);
      verify(publisher, times(1)).publishIndexEvents(captor.capture());
      assertThat(captor.getValue()).hasSize(1);
      assertThat(captor.getValue().get(0).getAction()).isEqualTo(IndexEventAction.INDEX);
      assertThat(captor.getValue().get(0).getRecordId()).isEqualTo(String.valueOf(id));
      assertThat(captor.getValue().get(0).getRecord().getValueString("name")).isEqualTo("widget");
   }



   /*******************************************************************************
    ** Index display values and possible value labels.
    ******************************************************************************/
   @Test
   void testInsert_indexesDisplayValuesAndPossibleValueLabels() throws QException
   {
      InsertInput companyInsert = new InsertInput();
      companyInsert.setTableName(COMPANY_TABLE);
      companyInsert.setRecords(List.of(new QRecord().withValue("name", "Acme Corp")));
      Integer companyId = new InsertAction().execute(companyInsert).getRecords().get(0).getValueInteger("id");

      InsertInput insertInput = new InsertInput();
      insertInput.setTableName(TEST_ENTITY_TABLE);
      insertInput.setRecords(List.of(new QRecord().withValue("name", "widget").withValue("description", "d").withValue("companyId", companyId)));
      new InsertAction().execute(insertInput);

      ArgumentCaptor<List<IndexEvent>> captor = ArgumentCaptor.forClass(List.class);
      verify(publisher, times(1)).publishIndexEvents(captor.capture());
      QRecord indexed = captor.getValue().get(0).getRecord();
      assertThat(indexed.getValueInteger("companyId")).isEqualTo(companyId);
      assertThat(indexed.getDisplayValue("companyId")).as("the PVS label, not the raw key").isEqualTo("Acme Corp");
      assertThat(indexed.getRecordLabel()).isEqualTo("widget - Acme Corp");
   }



   /*******************************************************************************
    ** Record failed insert reads only after commit.
    ******************************************************************************/
   @Test
   void testInsert_reReadFails_recordsFailedEventsAfterCommit() throws QException
   {
      QBackendTransaction transaction = new QBackendTransaction();
      try(MockedConstruction<QueryAction> ignored = failingQueries(new QException("possible-value backend unavailable")))
      {
         assertThatCode(() -> new QuickSearchRecordChangeListener().onRecordsChanged(changeEvent(RecordChangeType.INSERT, transaction, 7, 8))).doesNotThrowAnyException();
      }

      assertThat(queryFailedEvents()).isEmpty();
      assertThat(realTimeErrorCount()).isZero();
      transaction.commit();
      assertThat(realTimeErrorCount()).isEqualTo(2);

      List<QRecord> failed = queryFailedEvents();
      assertThat(failed).extracting(r -> r.getValueString("recordId")).containsExactlyInAnyOrder("7", "8");
      assertThat(failed).allSatisfy(r ->
      {
         assertThat(r.getValueString("action")).isEqualTo("INDEX");
         assertThat(r.getValueString("status")).isEqualTo(QuickSearchFailedEvent.STATUS_PENDING);
         assertThat(r.getValueString("errorMessage")).contains("possible-value backend unavailable");
      });
      verify(publisher, never()).publishIndexEvents(anyList());
   }



   /*******************************************************************************
    ** Log the failed insert read and discard replay work on rollback.
    ******************************************************************************/
   @Test
   void testInsert_reReadFailsThenRollback_logsCauseAndRecordsNothing() throws QException
   {
      QCollectingLogger   collectingLogger = QLogger.activateCollectingLoggerForClass(QuickSearchRecordChangeListener.class);
      QBackendTransaction transaction      = new QBackendTransaction();
      try(MockedConstruction<QueryAction> ignored = failingQueries(new NoClassDefFoundError("com/example/pvs/Provider")))
      {
         new QuickSearchRecordChangeListener().onRecordsChanged(changeEvent(RecordChangeType.INSERT, transaction, 7));
      }
      finally
      {
         QLogger.deactivateCollectingLoggerForClass(QuickSearchRecordChangeListener.class);
      }
      transaction.rollback();

      assertThat(queryFailedEvents()).isEmpty();
      assertThat(collectingLogger.getCollectedMessages()).anySatisfy(m ->
      {
         assertThat(m.getLevel()).isEqualTo(Level.WARN);
         assertThat(m.getMessage()).contains("Could not re-read inserted records").contains(TEST_ENTITY_TABLE).contains("com/example/pvs/Provider");
      });
   }



   /*******************************************************************************
    ** Delay insert publication until commit.
    ******************************************************************************/
   @Test
   void testInsert_withTransaction_publishesOnlyAfterCommit() throws QException
   {
      QBackendTransaction transaction = new QBackendTransaction();
      insert("widget", transaction);

      verify(publisher, never()).publishIndexEvents(anyList());

      transaction.commit();
      verify(publisher, times(1)).publishIndexEvents(anyList());
   }



   /*******************************************************************************
    ** Discard pending insert work on rollback.
    ******************************************************************************/
   @Test
   void testInsert_withTransaction_rollbackNeverPublishes() throws QException
   {
      QBackendTransaction transaction = new QBackendTransaction();
      insert("widget", transaction);
      transaction.rollback();

      verify(publisher, never()).publishIndexEvents(anyList());
   }



   /*******************************************************************************
    ** Fetch the whole record after a partial update.
    ******************************************************************************/
   @Test
   void testUpdate_reReadsFullRecord() throws QException
   {
      Integer id = insert("widget", null);

      UpdateInput updateInput = new UpdateInput();
      updateInput.setTableName(TEST_ENTITY_TABLE);
      updateInput.setRecords(List.of(new QRecord().withValue("id", id).withValue("description", "changed")));
      new UpdateAction().execute(updateInput);

      ArgumentCaptor<List<IndexEvent>> captor = ArgumentCaptor.forClass(List.class);
      verify(publisher, times(2)).publishIndexEvents(captor.capture());
      IndexEvent updateEvent = captor.getAllValues().get(1).get(0);
      assertThat(updateEvent.getRecord().getValueString("name")).isEqualTo("widget");
      assertThat(updateEvent.getRecord().getValueString("description")).isEqualTo("changed");
   }



   /*******************************************************************************
    ** Publish deletion events.
    ******************************************************************************/
   @Test
   void testDelete_publishesDeleteEvents() throws QException
   {
      Integer id = insert("widget", null);

      DeleteInput deleteInput = new DeleteInput();
      deleteInput.setTableName(TEST_ENTITY_TABLE);
      deleteInput.setPrimaryKeys(List.of(id));
      new DeleteAction().execute(deleteInput);

      ArgumentCaptor<List<IndexEvent>> captor = ArgumentCaptor.forClass(List.class);
      verify(publisher, times(1)).publishDeleteEvents(captor.capture());
      assertThat(captor.getValue()).hasSize(1);
      assertThat(captor.getValue().get(0).getAction()).isEqualTo(IndexEventAction.DELETE);
      assertThat(captor.getValue().get(0).getRecordId()).isEqualTo(String.valueOf(id));
   }



   /*******************************************************************************
    ** Record publication failures without failing the original write.
    ******************************************************************************/
   @Test
   void testPublishFailure_writesFailedEventAndDoesNotFailWrite() throws QException
   {
      doThrow(new QException("cluster down")).when(publisher).publishIndexEvents(anyList());

      Integer id = insert("widget", null);
      assertThat(id).isNotNull();

      QueryInput queryInput = new QueryInput();
      queryInput.setTableName(QuickSearchFailedEvent.TABLE_NAME);
      List<QRecord> failed = new QueryAction().execute(queryInput).getRecords();
      assertThat(failed).hasSize(1);
      assertThat(failed.get(0).getValueString("tableName")).isEqualTo(TEST_ENTITY_TABLE);
      assertThat(failed.get(0).getValueString("recordId")).isEqualTo(String.valueOf(id));
      assertThat(failed.get(0).getValueString("action")).isEqualTo("INDEX");
      assertThat(failed.get(0).getValueString("errorMessage")).contains("cluster down");
      assertThat(failed.get(0).getValueString("status")).isEqualTo(QuickSearchFailedEvent.STATUS_PENDING);
   }



   /*******************************************************************************
    ** Count failed events, including repeated failures, rather than batches.
    *******************************************************************************/
   @Test
   void testPublishFailure_incrementsErrorCount() throws QException
   {
      insertIndexRowWithStatus(AbstractIndexingStep.STATUS_ACTIVE);
      doThrow(new QException("cluster down")).when(publisher).publishDeleteEvents(anyList());
      List<IndexEvent> events = List.of(
         new IndexEvent().withTableName(TEST_ENTITY_TABLE).withRecordId("7").withAction(IndexEventAction.DELETE),
         new IndexEvent().withTableName(TEST_ENTITY_TABLE).withRecordId("8").withAction(IndexEventAction.DELETE));

      QuickSearchRecordChangeListener.publish(runtime, List.of(), events);
      assertThat(realTimeErrorCount()).isEqualTo(2);
      QuickSearchRecordChangeListener.publish(runtime, List.of(), events);
      assertThat(realTimeErrorCount()).isEqualTo(4);
      assertThat(queryFailedEvents()).hasSize(4);
   }



   /*******************************************************************************
    ** Independent listeners must not overwrite each other's increments.
    *******************************************************************************/
   @Test
   void testConcurrentFailures_preserveErrorCount() throws Exception
   {
      insertIndexRowWithStatus(AbstractIndexingStep.STATUS_ACTIVE);
      doThrow(new QException("cluster down")).when(publisher).publishDeleteEvents(anyList());
      QInstance instance = QContext.getQInstance();
      CountDownLatch start = new CountDownLatch(1);
      try(var executor = Executors.newFixedThreadPool(4))
      {
         List<Future<?>> futures = new ArrayList<>();
         for(Integer worker = 0; worker < 4; worker++)
         {
            futures.add(executor.submit(() ->
            {
               QContext.init(instance, new QSession());
               try
               {
                  assertThat(start.await(10, TimeUnit.SECONDS)).isTrue();
                  for(Integer i = 0; i < 5; i++)
                  {
                     QuickSearchRecordChangeListener.publish(runtime, List.of(), List.of(
                        new IndexEvent().withTableName(TEST_ENTITY_TABLE).withRecordId("7").withAction(IndexEventAction.DELETE)));
                  }
               }
               finally
               {
                  QContext.clear();
               }
               return (null);
            }));
         }
         start.countDown();
         for(Future<?> future : futures)
         {
            future.get(20, TimeUnit.SECONDS);
         }
      }
      assertThat(realTimeErrorCount()).isEqualTo(20);
   }



   /*******************************************************************************
    ** Counter storage failure must leave the source write and replay intact.
    *******************************************************************************/
   @Test
   void testCounterUpdateFails_doesNotFailWrite() throws QException
   {
      insertIndexRowWithStatus(AbstractIndexingStep.STATUS_ACTIVE);
      doThrow(new QException("cluster down")).when(publisher).publishIndexEvents(anyList());
      try(MockedConstruction<UpdateAction> ignored = mockConstruction(UpdateAction.class, (mock, context) ->
         when(mock.execute(any(UpdateInput.class))).thenThrow(new QException("counter unavailable"))))
      {
         assertThat(insert("widget", null)).isNotNull();
      }
      assertThat(queryFailedEvents()).hasSize(1);
   }



   /*******************************************************************************
    ** Read the persisted counter from the memory backend.
    *******************************************************************************/
   private Integer realTimeErrorCount() throws QException
   {
      QueryInput input = new QueryInput();
      input.setTableName(QuickSearchIndex.TABLE_NAME);
      return (new QueryAction().execute(input).getRecords().get(0).getValueInteger("realTimeErrorCount"));
   }



   /*******************************************************************************
    ** Skip disabled tables.
    ******************************************************************************/
   @Test
   void testDisabledTable_isSkipped() throws QException
   {
      InsertInput insertInput = new InsertInput();
      insertInput.setTableName(QuickSearchIndex.TABLE_NAME);
      insertInput.setRecords(List.of(new QRecord().withValue("tableName", TEST_ENTITY_TABLE).withValue("enabled", false)));
      new InsertAction().execute(insertInput);
      runtime.invalidateEnabledCache();

      insert("widget", null);
      verify(publisher, never()).publishIndexEvents(anyList());
   }



   /*******************************************************************************
    ** Capture deletes for the replacement index during a rebuild.
    ******************************************************************************/
   @Test
   void testDelete_duringFullReindex_isCapturedForTheNewIndex() throws QException
   {
      insertIndexRowWithStatus(AbstractIndexingStep.STATUS_REBUILDING);
      Integer id = insert("widget", null);
      delete(id);

      verify(publisher, times(1)).publishDeleteEvents(anyList());

      List<QRecord> captured = queryFailedEvents();
      assertThat(captured).hasSize(1);
      assertThat(captured.get(0).getValueString("tableName")).isEqualTo(TEST_ENTITY_TABLE);
      assertThat(captured.get(0).getValueString("recordId")).isEqualTo(String.valueOf(id));
      assertThat(captured.get(0).getValueString("action")).isEqualTo("DELETE");
      assertThat(captured.get(0).getValueString("status")).isEqualTo(QuickSearchFailedEvent.STATUS_AWAITING_REINDEX);
   }



   /*******************************************************************************
    ** Keep both replay rows if a delete fails during a rebuild.
    ******************************************************************************/
   @Test
   void testDelete_publishFailureDuringFullReindex_recordsBothRows() throws QException
   {
      doThrow(new QException("cluster down")).when(publisher).publishDeleteEvents(anyList());
      insertIndexRowWithStatus(AbstractIndexingStep.STATUS_REBUILDING);
      delete(insert("widget", null));

      assertThat(queryFailedEvents()).extracting(r -> r.getValueString("status"))
         .containsExactlyInAnyOrder(QuickSearchFailedEvent.STATUS_PENDING, QuickSearchFailedEvent.STATUS_AWAITING_REINDEX);
   }



   /*******************************************************************************
    ** Avoid capturing deletes outside a rebuild.
    ******************************************************************************/
   @Test
   void testDelete_withoutFullReindex_isNotCaptured() throws QException
   {
      insertIndexRowWithStatus(AbstractIndexingStep.STATUS_ACTIVE);
      delete(insert("widget", null));

      verify(publisher, times(1)).publishDeleteEvents(anyList());
      assertThat(queryFailedEvents()).isEmpty();
   }



   /*******************************************************************************
    ** Pass captured work to basepull if the rebuild finishes before insertion.
    ******************************************************************************/
   @Test
   void testCapture_rebuildFinishedBeforeInsert_handsRowsToBasepull() throws QException
   {
      ////////////////////////////////////////////////////////////////////////
      // the second read sees the rebuild finished, as if it ended between //
      // the first read and the insert                                     //
      ////////////////////////////////////////////////////////////////////////
      insertIndexRowWithStatus(AbstractIndexingStep.STATUS_ACTIVE);
      List<IndexEvent> events = List.of(new IndexEvent().withAction(IndexEventAction.DELETE).withTableName(TEST_ENTITY_TABLE).withRecordId("7"));

      List<QRecord> inserted = QuickSearchRecordChangeListener.insertFailedEventRows(runtime, events, "captured", QuickSearchFailedEvent.STATUS_AWAITING_REINDEX);
      QuickSearchRecordChangeListener.handOverIfRebuildFinished(runtime, TEST_ENTITY_TABLE, inserted);

      List<QRecord> rows = queryFailedEvents();
      assertThat(rows).hasSize(1);
      assertThat(rows.get(0).getValueString("status")).isEqualTo(QuickSearchFailedEvent.STATUS_PENDING);
   }



   /*******************************************************************************
    ** Record failed update reads after commit.
    ******************************************************************************/
   @Test
   void testUpdate_reReadFails_recordsFailedEventsAfterCommit() throws QException
   {
      insertIndexRowWithStatus(AbstractIndexingStep.STATUS_ACTIVE);
      QBackendTransaction transaction = new QBackendTransaction();
      try(MockedConstruction<QueryAction> ignored = failingQueries(new QException("possible-value backend unavailable")))
      {
         assertThatCode(() -> new QuickSearchRecordChangeListener().onRecordsChanged(updateEvent(transaction, 7, 8))).doesNotThrowAnyException();
      }

      assertThat(queryFailedEvents()).isEmpty();
      assertThat(realTimeErrorCount()).isNull();
      transaction.commit();
      assertThat(realTimeErrorCount()).isEqualTo(2);

      List<QRecord> failed = queryFailedEvents();
      assertThat(failed).extracting(r -> r.getValueString("recordId")).containsExactlyInAnyOrder("7", "8");
      assertThat(failed).allSatisfy(r ->
      {
         assertThat(r.getValueString("tableName")).isEqualTo(TEST_ENTITY_TABLE);
         assertThat(r.getValueString("action")).isEqualTo("INDEX");
         assertThat(r.getValueString("status")).isEqualTo(QuickSearchFailedEvent.STATUS_PENDING);
         assertThat(r.getValueString("errorMessage")).contains("possible-value backend unavailable");
      });
      verify(publisher, never()).publishIndexEvents(anyList());
   }



   /*******************************************************************************
    ** Log the failed update read and discard replay work on rollback.
    ******************************************************************************/
   @Test
   void testUpdate_reReadFailsThenRollback_logsCauseAndRecordsNothing() throws QException
   {
      QCollectingLogger   collectingLogger = QLogger.activateCollectingLoggerForClass(QuickSearchRecordChangeListener.class);
      QBackendTransaction transaction      = new QBackendTransaction();
      try(MockedConstruction<QueryAction> ignored = failingQueries(new QException("possible-value backend unavailable")))
      {
         new QuickSearchRecordChangeListener().onRecordsChanged(updateEvent(transaction, 7, 8));
      }
      finally
      {
         QLogger.deactivateCollectingLoggerForClass(QuickSearchRecordChangeListener.class);
      }
      transaction.rollback();

      assertThat(queryFailedEvents()).isEmpty();
      assertThat(collectingLogger.getCollectedMessages()).anySatisfy(m ->
      {
         assertThat(m.getLevel()).isEqualTo(Level.WARN);
         assertThat(m.getMessage()).contains("Could not re-read updated records").contains(TEST_ENTITY_TABLE).contains("\"recordCount\":2").doesNotContain("changed");
         assertThat(m.getMessage()).contains("possible-value backend unavailable");
      });
   }



   /*******************************************************************************
    ** Retain replay events after linkage errors during update reads.
    ******************************************************************************/
   @Test
   void testUpdate_reReadFailsLinkage_recordsFailedEvents() throws QException
   {
      try(MockedConstruction<QueryAction> ignored = failingQueries(new NoClassDefFoundError("com/example/pvs/Provider")))
      {
         assertThatCode(() -> new QuickSearchRecordChangeListener().onRecordsChanged(updateEvent(null, 7))).doesNotThrowAnyException();
      }

      List<QRecord> failed = queryFailedEvents();
      assertThat(failed).extracting(r -> r.getValueString("recordId")).containsExactly("7");
      assertThat(failed.get(0).getValueString("errorMessage")).contains("com/example/pvs/Provider");
   }



   /*******************************************************************************
    ** Record failures immediately outside a transaction.
    ******************************************************************************/
   @Test
   void testUpdate_reReadFailsWithoutTransaction_recordsImmediately() throws QException
   {
      try(MockedConstruction<QueryAction> ignored = failingQueries(new QException("possible-value backend unavailable")))
      {
         new QuickSearchRecordChangeListener().onRecordsChanged(updateEvent(null, 7));
      }

      assertThat(queryFailedEvents()).extracting(r -> r.getValueString("recordId")).containsExactly("7");
   }



   /*******************************************************************************
    ** Log both the update read and replay failure without propagating them.
    ******************************************************************************/
   @Test
   void testUpdate_reReadAndRecordingBothFail_logsAndDoesNotThrow()
   {
      QCollectingLogger collectingLogger = QLogger.activateCollectingLoggerForClass(QuickSearchRecordChangeListener.class);
      try(MockedConstruction<QueryAction> ignoredQueries = failingQueries(new QException("possible-value backend unavailable"));
         MockedConstruction<InsertAction> ignoredInserts = mockConstruction(InsertAction.class, (mock, context) ->
            when(mock.execute(any(InsertInput.class))).thenThrow(new QException("failed-event table unavailable"))))
      {
         assertThatCode(() -> new QuickSearchRecordChangeListener().onRecordsChanged(updateEvent(null, 7))).doesNotThrowAnyException();
      }
      finally
      {
         QLogger.deactivateCollectingLoggerForClass(QuickSearchRecordChangeListener.class);
      }

      assertThat(collectingLogger.getCollectedMessages())
         .anySatisfy(m ->
         {
            assertThat(m.getLevel()).isEqualTo(Level.WARN);
            assertThat(m.getMessage()).contains("Could not re-read updated records").contains(TEST_ENTITY_TABLE).doesNotContain("changed");
         })
         .anySatisfy(m ->
         {
            assertThat(m.getLevel()).isEqualTo(Level.ERROR);
            assertThat(m.getMessage()).contains("Could not record failed index events");
         });
   }



   /*******************************************************************************
    ** Retain failed events after a client construction linkage error.
    ******************************************************************************/
   @Test
   void testClientBuildFailsLinkage_recordsFailedEvents() throws QException
   {
      //////////////////////////////////////////////////////////////////
      // no host publisher: the first write builds the client lazily, //
      // and a missing optional library fails linkage there           //
      //////////////////////////////////////////////////////////////////
      runtime.getConfig().setIndexEventPublisher(null);
      runtime.getConfig().setTransportCustomizer(new QCodeReference(MissingLibraryTransportCustomizer.class));

      Integer id = insert("widget", null);

      List<QRecord> failed = queryFailedEvents();
      assertThat(failed).hasSize(1);
      assertThat(failed.get(0).getValueString("recordId")).isEqualTo(String.valueOf(id));
      assertThat(failed.get(0).getValueString("action")).isEqualTo("INDEX");
      assertThat(failed.get(0).getValueString("errorMessage")).contains(MissingLibraryTransportCustomizer.MISSING_CLASS);
   }



   /*******************************************************************************
    ** Retain failed events after a publication linkage error.
    ******************************************************************************/
   @Test
   void testPublishFailsLinkage_recordsFailedEvents() throws QException
   {
      doThrow(new NoClassDefFoundError("com/example/broker/Client")).when(publisher).publishDeleteEvents(anyList());
      Integer id = insert("widget", null);
      delete(id);

      List<QRecord> failed = queryFailedEvents();
      assertThat(failed).hasSize(1);
      assertThat(failed.get(0).getValueString("recordId")).isEqualTo(String.valueOf(id));
      assertThat(failed.get(0).getValueString("action")).isEqualTo("DELETE");
      assertThat(failed.get(0).getValueString("errorMessage")).contains("com/example/broker/Client");
   }



   /*******************************************************************************
    ** Simulate failed record reads.
    ******************************************************************************/
   private MockedConstruction<QueryAction> failingQueries(Throwable failure)
   {
      /////////////////////////////////////////////////////////
      // read the enabled flag first, so only the listener's //
      // re-read meets the failing QueryAction               //
      /////////////////////////////////////////////////////////
      runtime.isTableEnabled(TEST_ENTITY_TABLE);
      return (mockConstruction(QueryAction.class, (mock, context) ->
         when(mock.execute(any(QueryInput.class))).thenThrow(failure)));
   }



   /*******************************************************************************
    ** Build an update event.
    ******************************************************************************/
   private RecordChangeEvent updateEvent(QBackendTransaction transaction, Integer... ids)
   {
      return (changeEvent(RecordChangeType.UPDATE, transaction, ids));
   }



   /*******************************************************************************
    ** Build a change event for the listener.
    ******************************************************************************/
   private RecordChangeEvent changeEvent(RecordChangeType type, QBackendTransaction transaction, Integer... ids)
   {
      List<QRecord> records = new ArrayList<>();
      for(Integer id : ids)
      {
         records.add(new QRecord().withValue("id", id).withValue("description", "changed"));
      }
      return (new RecordChangeEvent().withTableName(TEST_ENTITY_TABLE).withType(type).withRecords(records).withTransaction(transaction));
   }



   /*******************************************************************************
    ** Delete through the test backend.
    ******************************************************************************/
   private void delete(Integer id) throws QException
   {
      DeleteInput deleteInput = new DeleteInput();
      deleteInput.setTableName(TEST_ENTITY_TABLE);
      deleteInput.setPrimaryKeys(List.of(id));
      new DeleteAction().execute(deleteInput);
   }



   /*******************************************************************************
    ** Set up an index row in the requested state.
    ******************************************************************************/
   private void insertIndexRowWithStatus(String status) throws QException
   {
      InsertInput insertInput = new InsertInput();
      insertInput.setTableName(QuickSearchIndex.TABLE_NAME);
      insertInput.setRecords(List.of(new QRecord().withValue("tableName", TEST_ENTITY_TABLE).withValue("enabled", true).withValue("status", status)));
      new InsertAction().execute(insertInput);
      runtime.invalidateEnabledCache();
   }



   /*******************************************************************************
    ** Read events waiting for replay.
    ******************************************************************************/
   private List<QRecord> queryFailedEvents() throws QException
   {
      QueryInput queryInput = new QueryInput();
      queryInput.setTableName(QuickSearchFailedEvent.TABLE_NAME);
      return (new QueryAction().execute(queryInput).getRecords());
   }



   /*******************************************************************************
    ** Capture a delete even if the rebuild ends during publication.
    ******************************************************************************/
   @Test
   void testDelete_rebuildEndsDuringPublish_isStillCaptured() throws QException
   {
      ////////////////////////////////////////////////////////////////////////////
      // the reindex swaps the alias and clears REBUILDING while the delete is //
      // being published to the old index: the status read must come first    //
      ////////////////////////////////////////////////////////////////////////////
      insertIndexRowWithStatus(AbstractIndexingStep.STATUS_REBUILDING);
      Integer id = insert("widget", null);
      doAnswer(invocation ->
      {
         setIndexRowStatus(AbstractIndexingStep.STATUS_ACTIVE);
         return (null);
      }).when(publisher).publishDeleteEvents(anyList());

      delete(id);

      List<QRecord> rows = queryFailedEvents();
      assertThat(rows).hasSize(1);
      assertThat(rows.get(0).getValueString("recordId")).isEqualTo(String.valueOf(id));
      assertThat(rows.get(0).getValueString("action")).isEqualTo("DELETE");
      assertThat(rows.get(0).getValueString("status")).isEqualTo(QuickSearchFailedEvent.STATUS_PENDING);
   }



   /*******************************************************************************
    ** Change the index row state.
    ******************************************************************************/
   private void setIndexRowStatus(String status) throws QException
   {
      QueryInput queryInput = new QueryInput();
      queryInput.setTableName(QuickSearchIndex.TABLE_NAME);
      QRecord row = new QueryAction().execute(queryInput).getRecords().get(0);

      UpdateInput updateInput = new UpdateInput();
      updateInput.setTableName(QuickSearchIndex.TABLE_NAME);
      updateInput.setRecords(List.of(new QRecord().withValue("id", row.getValue("id")).withValue("status", status)));
      new UpdateAction().execute(updateInput);
   }

}
