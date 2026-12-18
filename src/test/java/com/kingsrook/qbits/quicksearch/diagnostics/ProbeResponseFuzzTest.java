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

package com.kingsrook.qbits.quicksearch.diagnostics;


import java.util.Random;
import java.util.Set;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;


/*******************************************************************************
 ** Generate search responses with repeated IDs and synthetic display data.
 *******************************************************************************/
class ProbeResponseFuzzTest
{
   private static final ObjectMapper JSON = new ObjectMapper();



   /*******************************************************************************
    ** A readable numeric key does not grant access to the same key in another
    ** table. An unexpected hits shape must not return unexamined content.
    *******************************************************************************/
   @Test
   void rejectsMismatchedOrMalformedHits()
   {
      String different = "{\"hits\":{\"hits\":[{\"_id\":\"delivery:1\",\"_source\":{\"sourceTable\":\"delivery\",\"recordId\":\"1\",\"recordLabel\":\"private\"}}]}}";
      assertThat(SearchPlayground.redactResponse(different, "pallet", Set.of("1"))).doesNotContain("private");
      assertThat(SearchPlayground.redactResponse("{\"hits\":{\"hits\":{\"data\":\"private\"}}}", "pallet", Set.of())).doesNotContain("private");
   }



   /*******************************************************************************
    ** Retain exactly one authorized hit, even for IDs containing delimiters.
    *******************************************************************************/
   @Test
   void generatedProbesKeepOnlyAuthorizedHits() throws Exception
   {
      int iterations = Integer.getInteger("quickSearch.fuzzIterations", 256);
      assertThat(iterations).isBetween(1, 65_536);
      Random random = new Random(Long.getLong("quickSearch.fuzzSeed", 20261218L));
      for(int i = 0; i < iterations; i++)
      {
         String id = random.nextInt(1000) + ":part-" + i;
         ObjectNode response = JSON.createObjectNode();
         ObjectNode hits = response.putObject("hits").put("max_score", 8).put("total", 2);
         var rows = hits.putArray("hits");
         ObjectNode visible = hit(id, "visible");
         ObjectNode other = hit(id, "private");
         ObjectNode source = (ObjectNode) other.path("_source");
         switch(random.nextInt(7))
         {
            case 0 -> source.put("recordId", id + "-other");
            case 1 -> source.put("sourceTable", "inspection");
            case 2 -> other.put("_id", "inspection:" + id);
            case 3 -> source.remove("sourceTable");
            case 4 -> other.remove("_source");
            case 5 -> source.putArray("recordId").add(id);
            default -> other.putNull("_id");
         }
         rows.add(other);
         rows.insert(random.nextInt(2), visible);
         String safe = SearchPlayground.redactResponse(response.toString(), "pallet", Set.of(id));
         assertThat(safe).as("iteration %s", i).doesNotContain("private");
         var result = JSON.readTree(safe).path("hits");
         assertThat(result.path("hits")).isEqualTo(JSON.createArrayNode().add(visible));
         assertThat(result.has("max_score")).isFalse();
         assertThat(result.path("total").asText()).contains("redacted");
      }
   }



   /*******************************************************************************
    ** A probe carries a display label and a matching highlight.
    *******************************************************************************/
   private static ObjectNode hit(String id, String label)
   {
      ObjectNode hit = JSON.createObjectNode().put("_id", "pallet:" + id);
      hit.putObject("_source").put("sourceTable", "pallet").put("recordId", id).put("recordLabel", label);
      hit.putObject("highlight").putArray("searchableText").add(label);
      return (hit);
   }
}
