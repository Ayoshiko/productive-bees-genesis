package com.ayoshiko.productivebeesgenesis.port;
import com.google.gson.JsonObject;
import java.util.*;
/** PB 13's named attributes use the same ordering as PB 12's integer genes. */
public final class ForgeBeeDefinition {
 private static final Map<String,List<String>> VALUES=Map.of(
  "weather_tolerance",List.of("none","rain","any"),"temper",List.of("passive","normal","aggressive","hostile"),
  "behavior",List.of("diurnal","nocturnal","metaturnal"),"endurance",List.of("weak","normal","medium","strong"),
  "productivity",List.of("normal","medium","high","very_high"));
 public static JsonObject portableDefinition(JsonObject source){JsonObject result=source.deepCopy();var attributes=result.getAsJsonObject("attributes");if(attributes!=null)VALUES.forEach((key,values)->{var value=attributes.get(key);if(value!=null&&value.isJsonPrimitive()&&value.getAsJsonPrimitive().isNumber()){int index=value.getAsInt();if(index<0||index>=values.size())throw new IllegalArgumentException("Invalid bee gene "+key+": "+index);attributes.addProperty(key,key+"."+values.get(index));}});return result;}
 public static JsonObject nativeDefinition(JsonObject source){
  JsonObject result=source.deepCopy();var attributes=result.getAsJsonObject("attributes");if(attributes==null)return result;
  VALUES.forEach((key,values)->{var value=attributes.get(key);if(value!=null&&value.isJsonPrimitive()&&value.getAsJsonPrimitive().isString()){
   attributes.addProperty(key,nativeAttributeValue(key,value.getAsString()));
  }});return result;
 }
 public static int nativeAttributeValue(String key,String value){
  List<String> values=VALUES.get(key);
  if(values==null)throw new IllegalArgumentException("Unknown bee attribute "+key);
  String text=value.startsWith(key+".")?value.substring(key.length()+1):value;
  int index=values.indexOf(text);
  if(index<0)throw new IllegalArgumentException("Unknown bee attribute "+key+": "+value);
  return index;
 }
}
