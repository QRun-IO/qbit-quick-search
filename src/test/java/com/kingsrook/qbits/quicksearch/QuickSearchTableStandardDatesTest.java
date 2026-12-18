/*
 * Copyright (c) 2026 Kingsrook, LLC
 * SPDX-License-Identifier: Apache-2.0
 */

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


import java.time.Instant;
import java.util.List;
import com.kingsrook.qbits.quicksearch.annotations.QuickSearchField;
import com.kingsrook.qbits.quicksearch.annotations.QuickSearchable;
import com.kingsrook.qqq.backend.core.actions.tables.InsertAction;
import com.kingsrook.qqq.backend.core.actions.tables.UpdateAction;
import com.kingsrook.qqq.backend.core.context.QContext;
import com.kingsrook.qqq.backend.core.exceptions.QException;
import com.kingsrook.qqq.backend.core.model.actions.tables.insert.InsertInput;
import com.kingsrook.qqq.backend.core.model.actions.tables.update.UpdateInput;
import com.kingsrook.qqq.backend.core.model.data.QRecord;
import com.kingsrook.qqq.backend.core.model.metadata.QAuthenticationType;
import com.kingsrook.qqq.backend.core.model.metadata.QBackendMetaData;
import com.kingsrook.qqq.backend.core.model.metadata.QInstance;
import com.kingsrook.qqq.backend.core.model.metadata.authentication.QAuthenticationMetaData;
import com.kingsrook.qqq.backend.core.model.metadata.fields.DynamicDefaultValueBehavior;
import com.kingsrook.qqq.backend.core.model.metadata.fields.QFieldMetaData;
import com.kingsrook.qqq.backend.core.model.metadata.fields.QFieldType;
import com.kingsrook.qqq.backend.core.model.metadata.tables.QTableMetaData;
import com.kingsrook.qqq.backend.core.model.session.QSession;
import com.kingsrook.qqq.backend.core.modules.backend.implementations.memory.MemoryBackendModule;
import com.kingsrook.qqq.backend.core.modules.backend.implementations.memory.MemoryRecordStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;


/*******************************************************************************
 ** QQQ table standard: every table has a createDate and a modifyDate, typed
 ** DATE_TIME, not editable, maintained by the CREATE_DATE and MODIFY_DATE
 ** behaviors. The QBit writes all of its tables with QQQ's own insert and
 ** update actions (no raw SQL), so the behaviors are what sets the values;
 ** these tests walk every table the producer declares, so a table added later
 ** without the two dates fails here.
 *******************************************************************************/
class QuickSearchTableStandardDatesTest
{

   /*******************************************************************************
    ** A searchable entity for the produced instance.
    *******************************************************************************/
   @QuickSearchable(tableName = "person")
   static class PersonEntity
   {
      @QuickSearchField(weight = 3)
      private String name;
   }


   /*******************************************************************************
    **
    *******************************************************************************/
   @BeforeEach
   void setUp()
   {
      MemoryRecordStore.getInstance().reset();
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   @AfterEach
   void tearDown()
   {
      QContext.clear();
   }



   /*******************************************************************************
    ** Every table the producer declares has both dates, as the standard says.
    *******************************************************************************/
   @Test
   void everyTableHasTheTwoStandardDates()
   {
      for(QTableMetaData table : quickSearchTables(producedInstance()))
      {
         QFieldMetaData createDate = table.getFields().get("createDate");
         QFieldMetaData modifyDate = table.getFields().get("modifyDate");

         assertThat(createDate).as(table.getName() + " createDate").isNotNull();
         assertThat(createDate.getType()).as(table.getName() + " createDate type").isEqualTo(QFieldType.DATE_TIME);
         assertThat(createDate.getIsEditable()).as(table.getName() + " createDate editable").isFalse();
         assertThat(createDate.getBehaviors()).as(table.getName() + " createDate behaviors").contains(DynamicDefaultValueBehavior.CREATE_DATE);

         assertThat(modifyDate).as(table.getName() + " modifyDate").isNotNull();
         assertThat(modifyDate.getType()).as(table.getName() + " modifyDate type").isEqualTo(QFieldType.DATE_TIME);
         assertThat(modifyDate.getIsEditable()).as(table.getName() + " modifyDate editable").isFalse();
         assertThat(modifyDate.getBehaviors()).as(table.getName() + " modifyDate behaviors").contains(DynamicDefaultValueBehavior.MODIFY_DATE);
      }
   }



   /*******************************************************************************
    ** The entities that stand for the tables carry both dates too, so a row read
    ** back as an entity shows them.
    *******************************************************************************/
   @Test
   void everyEntityHasTheTwoStandardDates()
   {
      List<Class<?>> entities = List.of(
         com.kingsrook.qbits.quicksearch.model.QuickSearchIndex.class,
         com.kingsrook.qbits.quicksearch.model.QuickSearchIndexField.class,
         com.kingsrook.qbits.quicksearch.model.QuickSearchIndexRun.class,
         com.kingsrook.qbits.quicksearch.model.QuickSearchSettings.class,
         com.kingsrook.qbits.quicksearch.model.QuickSearchConfigTombstone.class,
         com.kingsrook.qbits.quicksearch.model.QuickSearchFailedEvent.class,
         com.kingsrook.qbits.quicksearch.model.QuickSearchDiagnosticEvent.class,
         com.kingsrook.qbits.quicksearch.model.QuickSearchValidationRun.class);
      assertThat(entities).hasSize(quickSearchTables(producedInstance()).size());
      for(Class<?> entity : entities)
      {
         assertThat(entity.getDeclaredFields()).extracting(java.lang.reflect.Field::getName)
            .as(entity.getSimpleName()).contains("createDate", "modifyDate");
      }
   }



   /*******************************************************************************
    ** Inserting a row, with QQQ's own insert action (the only way the QBit writes
    ** these tables), sets both dates; an update moves modifyDate and leaves
    ** createDate alone.
    *******************************************************************************/
   @Test
   void insertSetsBothDatesAndUpdateMovesModifyDateOnly() throws Exception
   {
      QInstance qInstance = producedInstance();
      for(QTableMetaData table : quickSearchTables(qInstance))
      {
         QRecord inserted = new InsertAction().execute(new InsertInput(table.getName()).withRecord(minimalRecord(table))).getRecords().get(0);
         assertThat(inserted.getErrors()).as(table.getName() + " insert errors").isEmpty();

         Instant createDate = inserted.getValueInstant("createDate");
         Instant modifyDate = inserted.getValueInstant("modifyDate");
         assertThat(createDate).as(table.getName() + " createDate after insert").isNotNull();
         assertThat(modifyDate).as(table.getName() + " modifyDate after insert").isNotNull();

         String changeField = changeableField(table);
         if(changeField == null)
         {
            continue;
         }

         Thread.sleep(20);
         QRecord update = new QRecord().withValue(table.getPrimaryKeyField(), inserted.getValue(table.getPrimaryKeyField())).withValue(changeField, changedValue(table.getField(changeField)));
         QRecord updated = new UpdateAction().execute(new UpdateInput(table.getName()).withRecord(update)).getRecords().get(0);
         assertThat(updated.getErrors()).as(table.getName() + " update errors").isEmpty();

         assertThat(updated.getValueInstant("modifyDate")).as(table.getName() + " modifyDate after update").isAfter(modifyDate);
         assertThat(updated.getValueInstant("createDate") == null || updated.getValueInstant("createDate").equals(createDate))
            .as(table.getName() + " createDate after update").isTrue();
      }
   }



   /*******************************************************************************
    ** The full reindex heartbeat writes a bare modifyDate: that still works, and
    ** the value is not older than what was there.
    *******************************************************************************/
   @Test
   void heartbeatWriteOfModifyDateOnlyStillMovesModifyDate() throws Exception
   {
      QInstance    qInstance = producedInstance();
      QTableMetaData runTable = qInstance.getTable("quick_search_index_run");
      QRecord inserted = new InsertAction().execute(new InsertInput(runTable.getName()).withRecord(minimalRecord(runTable))).getRecords().get(0);
      Instant before   = inserted.getValueInstant("modifyDate");

      Thread.sleep(20);
      QRecord heartbeat = new QRecord().withValue("id", inserted.getValue("id")).withValue("modifyDate", Instant.now());
      QRecord updated   = new UpdateAction().execute(new UpdateInput(runTable.getName()).withRecord(heartbeat)).getRecords().get(0);
      assertThat(updated.getValueInstant("modifyDate")).isAfter(before);
      assertThat(updated.getErrors()).isEmpty();
   }



   /*******************************************************************************
    ** A record with only what the table requires.
    *******************************************************************************/
   private QRecord minimalRecord(QTableMetaData table)
   {
      QRecord record = new QRecord();
      switch(table.getName())
      {
         case "quick_search_index" -> record.withValue("tableName", "person");
         case "quick_search_index_field" -> record.withValue("quickSearchIndexId", 1).withValue("fieldName", "name");
         default ->
         {
         }
      }
      return (record);
   }



   /*******************************************************************************
    ** A plain text or number field, not a key, a date or a possible-value
    ** picker, that an update can change; null if the table has none.
    *******************************************************************************/
   private String changeableField(QTableMetaData table)
   {
      return (table.getFields().values().stream()
         .filter(f -> !f.getName().equals(table.getPrimaryKeyField()))
         .filter(f -> f.getPossibleValueSourceName() == null)
         .filter(f -> f.getType() == QFieldType.STRING || f.getType() == QFieldType.INTEGER)
         .map(QFieldMetaData::getName)
         .findFirst().orElse(null));
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private java.io.Serializable changedValue(QFieldMetaData field)
   {
      return (field.getType() == QFieldType.INTEGER ? Integer.valueOf(7) : "changed");
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private List<QTableMetaData> quickSearchTables(QInstance qInstance)
   {
      List<QTableMetaData> tables = qInstance.getTables().values().stream()
         .filter(t -> t.getName().startsWith("quick_search_"))
         .sorted((a, b) -> a.getName().compareTo(b.getName()))
         .toList();
      assertThat(tables).as("the tables this QBit declares").hasSize(8);
      return (tables);
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private QInstance producedInstance()
   {
      try
      {
         QInstance qInstance = new QInstance();
         qInstance.addBackend(new QBackendMetaData().withName("memory").withBackendType(MemoryBackendModule.class));
         qInstance.withInstanceDefaultAuthentication(new QAuthenticationMetaData().withName("anonymous").withType(QAuthenticationType.FULLY_ANONYMOUS));
         qInstance.addTable(new QTableMetaData().withName("person").withBackendName("memory").withPrimaryKeyField("id")
            .withField(new QFieldMetaData("id", QFieldType.INTEGER).withIsEditable(false))
            .withField(new QFieldMetaData("name", QFieldType.STRING))
            .withField(new QFieldMetaData("modifyDate", QFieldType.DATE_TIME)));
         QContext.init(qInstance, new QSession());
         new QuickSearchQBitProducer().withConfig(new QuickSearchQBitConfig()
            .withStartupMode(QuickSearchStartupMode.DEGRADED)
            .withBackendName("memory")
            .withOpensearchHost("localhost")
            .withOpensearchPort(9200)
            .withOpensearchIndexName("table-standard")
            .withSearchableEntityClasses(List.of(PersonEntity.class))).produce(qInstance);
         return (qInstance);
      }
      catch(QException e)
      {
         throw (new IllegalStateException(e));
      }
   }

}
