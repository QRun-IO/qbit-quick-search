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

package com.kingsrook.qbits.quicksearch.api.extension;


import java.util.List;
import java.util.Set;
import com.kingsrook.qqq.backend.core.exceptions.QException;
import com.kingsrook.qqq.backend.core.model.data.QRecord;
import com.kingsrook.qqq.backend.core.model.metadata.QInstance;
import com.kingsrook.qqq.backend.core.model.metadata.tables.QTableMetaData;


/*******************************************************************************
 ** Search over a changing, externally managed catalog of QQQ tables. The
 ** caller owns the change feed, catalog lock and durable alias ownership.
 ** The provider owns all connections, query routing and document encoding.
 *******************************************************************************/
public interface CatalogSearch extends AutoCloseable
{
   /*******************************************************************************
    ** A fresh provider configuration. Opening reserves it for one catalog.
    *******************************************************************************/
   interface Settings
   {
      String getOpensearchIndexName();
      boolean isIndexable(QTableMetaData table, String field);
      CatalogSearch openCatalog(String sourceQBitName, boolean alongsideHost);
   }

   record Table(String name, String primaryKey, List<String> fields)
   {
      public Table
      {
         fields = List.copyOf(fields);
         if(fields.isEmpty())
         {
            throw new IllegalArgumentException("Specify at least one searchable field.");
         }
      }
   }

   record Key(String table, String id) {}

   /** Opaque, provider-encoded record. A null document means remove the old entry. */
   interface Document {}

   /*******************************************************************************
    ** Bounded operations on one projection. Any partial write throws. Activate
    ** only after the catalog transaction commits, including on peer servers.
    *******************************************************************************/
   interface Target
   {
      Set<String> physicalIndexes() throws QException;
      boolean exists() throws QException;
      String create(String suffix) throws QException;
      void discard(String index) throws QException;
      void swap(String index) throws QException;
      void refresh(String index) throws QException;
      Document document(String table, QRecord row);
      void put(String index, List<Document> documents) throws QException;
      void remove(List<Key> keys) throws QException;
      void activate();
   }

   void produceHost(QInstance graph, Settings fresh) throws QException;
   void contribute(QInstance graph);
   Target prepare(QInstance graph, List<Table> fields) throws QException;
   void offline();
   @Override void close();
}
