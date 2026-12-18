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

package com.kingsrook.qbits.quicksearch.metadata;


import com.kingsrook.qbits.quicksearch.QuickSearchQBitConfig;
import com.kingsrook.qqq.backend.core.exceptions.QException;
import com.kingsrook.qqq.backend.core.model.metadata.MetaDataProducerMultiOutput;
import com.kingsrook.qqq.backend.core.model.metadata.QInstance;
import com.kingsrook.qqq.backend.core.model.metadata.possiblevalues.QPossibleValueSource;
import com.kingsrook.qqq.backend.core.model.metadata.qbits.QBitComponentMetaDataProducer;


/*******************************************************************************
 ** Produces the data-driven config's join, field-list widget and
 ** possible-value sources (see QuickSearchConfigMetaDataHelper).
 *******************************************************************************/
public class QuickSearchConfigMetaDataProducer extends QBitComponentMetaDataProducer<MetaDataProducerMultiOutput, QuickSearchQBitConfig>
{

   /*******************************************************************************
    **
    *******************************************************************************/
   @Override
   public MetaDataProducerMultiOutput produce(QInstance qInstance) throws QException
   {
      QuickSearchQBitConfig       config = getQBitConfig();
      MetaDataProducerMultiOutput output = new MetaDataProducerMultiOutput();
      output.add(QuickSearchConfigMetaDataHelper.buildIndexFieldsJoin(config));
      output.add(QuickSearchConfigMetaDataHelper.buildIndexFieldsWidget(config));
      output.add(QuickSearchConfigMetaDataHelper.buildIndexRunsJoin(config));
      output.add(QuickSearchConfigMetaDataHelper.buildIndexRunsWidget(config));
      for(QPossibleValueSource possibleValueSource : QuickSearchConfigMetaDataHelper.buildCustomPossibleValueSources(config))
      {
         output.add(possibleValueSource);
      }
      for(QPossibleValueSource possibleValueSource : QuickSearchConfigMetaDataHelper.buildEnumPossibleValueSources(config))
      {
         output.add(possibleValueSource);
      }
      return (output);
   }



   /*******************************************************************************
    ** after tables, before the app
    *******************************************************************************/
   @Override
   public int getSortOrder()
   {
      return (150);
   }

}
