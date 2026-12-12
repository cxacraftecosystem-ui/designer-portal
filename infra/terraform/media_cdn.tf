variable "api_distribution_id" {
  description = "The API's CloudFront distribution. Its configuration is not managed here; its standard logs are."
  type        = string
  default     = "E2XKM13U9R3Q6"
}

variable "cdn_log_days" {
  description = "Days the CloudFront standard logs stay in the log bucket."
  type        = number
  default     = 30
}

variable "media_cdn_price_class" {
  description = "CloudFront price class for media. PriceClass_200 includes the edge locations in India."
  type        = string
  default     = "PriceClass_200"
}

provider "aws" {
  alias  = "us_east_1"
  region = "us-east-1"
}

locals {
  media_cdn_origin_id     = "media-s3"
  media_cdn_query_strings = ["response-content-disposition", "response-content-type"]
  media_cdn_immutable     = ["media/*", "thumbnails/*"]
  cdn_log_bucket          = "${var.project}-cdn-logs-${data.aws_caller_identity.current.account_id}"
  cdn_delivery_sources    = "arn:aws:logs:us-east-1:${data.aws_caller_identity.current.account_id}:delivery-source:*"
}

resource "aws_cloudfront_origin_access_control" "media" {
  name                              = "${var.project}-media"
  description                       = "CloudFront reads the private media bucket"
  origin_access_control_origin_type = "s3"
  signing_behavior                  = "always"
  signing_protocol                  = "sigv4"
}

resource "aws_cloudfront_public_key" "media" {
  name        = "${var.project}-media-signer-2026-12"
  comment     = "Signs short-lived media URLs; the private key is in SSM and the MEDIA_CDN_PRIVATE_KEY secret"
  encoded_key = <<-EOT
    -----BEGIN PUBLIC KEY-----
    MIIBIjANBgkqhkiG9w0BAQEFAAOCAQ8AMIIBCgKCAQEAmAxBqvhAy5IJfhNcVyY6
    ETYTwgWLwbyE8w4zTbwszJfDlMuQEh0NdjiaxHQs/cPW5DrwsXYZiljwGjMJPEGq
    UQsH69XC8BBSEHrM7IJBvP/Rh+anOuI5zGzuzuAYGg7xL0S8DWiCZEdc5cO57c0O
    iTNcg8RnlyYdTbAaVAPMs0E0G4jR7OmIXOegdMmc2AQFOTFMqP/ENiRoQiF3XJuR
    sm1chzAtSAsEeH188wFuSUq1n9jcvY0zjtAukCaG0NA7M2pjTBOmVphX4tXUBVrw
    wnmT/CHi6j6Yqg/xFv9VkUvdxzOFLC2K2hPbUna9Isozg8sM8liFGzopvJNt7WRn
    7wIDAQAB
    -----END PUBLIC KEY-----
  EOT
}

resource "aws_cloudfront_key_group" "media" {
  name    = "${var.project}-media-signers"
  comment = "Keys the API signs media URLs with"
  items   = [aws_cloudfront_public_key.media.id]
}

resource "aws_cloudfront_cache_policy" "media_immutable" {
  name        = "${var.project}-media-immutable"
  comment     = "Uploads and thumbnails never change under their key; the URL signature stays out of the cache key"
  min_ttl     = 0
  default_ttl = 2592000
  max_ttl     = 31536000

  parameters_in_cache_key_and_forwarded_to_origin {
    enable_accept_encoding_brotli = true
    enable_accept_encoding_gzip   = true

    cookies_config {
      cookie_behavior = "none"
    }

    headers_config {
      header_behavior = "none"
    }

    query_strings_config {
      query_string_behavior = "whitelist"
      query_strings {
        items = local.media_cdn_query_strings
      }
    }
  }
}

resource "aws_cloudfront_cache_policy" "media_rewritable" {
  name        = "${var.project}-media-rewritable"
  comment     = "Exports, reports and releases can be written again under the same key"
  min_ttl     = 0
  default_ttl = 60
  max_ttl     = 300

  parameters_in_cache_key_and_forwarded_to_origin {
    enable_accept_encoding_brotli = true
    enable_accept_encoding_gzip   = true

    cookies_config {
      cookie_behavior = "none"
    }

    headers_config {
      header_behavior = "none"
    }

    query_strings_config {
      query_string_behavior = "whitelist"
      query_strings {
        items = local.media_cdn_query_strings
      }
    }
  }
}

data "aws_cloudfront_origin_request_policy" "cors_s3" {
  name = "Managed-CORS-S3Origin"
}

resource "aws_cloudfront_response_headers_policy" "media" {
  name    = "${var.project}-media-cors"
  comment = "The same browser origins the bucket's CORS rule allows"

  cors_config {
    access_control_allow_credentials = false
    access_control_max_age_sec       = 3000
    origin_override                  = true

    access_control_allow_headers {
      items = ["*"]
    }

    access_control_allow_methods {
      items = ["GET", "HEAD", "OPTIONS"]
    }

    access_control_allow_origins {
      items = var.cors_allowed_origins
    }

    access_control_expose_headers {
      items = ["ETag", "Content-Length", "Content-Range", "Accept-Ranges"]
    }
  }

  security_headers_config {
    content_type_options {
      override = true
    }
  }
}

resource "aws_cloudfront_distribution" "media" {
  enabled         = true
  is_ipv6_enabled = true
  http_version    = "http2and3"
  price_class     = var.media_cdn_price_class
  comment         = "${var.project} media, signed URLs only"

  origin {
    origin_id                = local.media_cdn_origin_id
    domain_name              = aws_s3_bucket.media.bucket_regional_domain_name
    origin_access_control_id = aws_cloudfront_origin_access_control.media.id
    connection_attempts      = 2
    connection_timeout       = 3
  }

  default_cache_behavior {
    target_origin_id           = local.media_cdn_origin_id
    viewer_protocol_policy     = "https-only"
    allowed_methods            = ["GET", "HEAD", "OPTIONS"]
    cached_methods             = ["GET", "HEAD"]
    compress                   = true
    cache_policy_id            = aws_cloudfront_cache_policy.media_rewritable.id
    origin_request_policy_id   = data.aws_cloudfront_origin_request_policy.cors_s3.id
    response_headers_policy_id = aws_cloudfront_response_headers_policy.media.id
    trusted_key_groups         = [aws_cloudfront_key_group.media.id]
  }

  dynamic "ordered_cache_behavior" {
    for_each = local.media_cdn_immutable
    content {
      path_pattern               = ordered_cache_behavior.value
      target_origin_id           = local.media_cdn_origin_id
      viewer_protocol_policy     = "https-only"
      allowed_methods            = ["GET", "HEAD", "OPTIONS"]
      cached_methods             = ["GET", "HEAD"]
      compress                   = true
      cache_policy_id            = aws_cloudfront_cache_policy.media_immutable.id
      origin_request_policy_id   = data.aws_cloudfront_origin_request_policy.cors_s3.id
      response_headers_policy_id = aws_cloudfront_response_headers_policy.media.id
      trusted_key_groups         = [aws_cloudfront_key_group.media.id]
    }
  }

  restrictions {
    geo_restriction {
      restriction_type = "none"
    }
  }

  viewer_certificate {
    cloudfront_default_certificate = true
  }
}

resource "aws_s3_bucket" "cdn_logs" {
  provider = aws.us_east_1
  bucket   = local.cdn_log_bucket
}

resource "aws_s3_bucket_ownership_controls" "cdn_logs" {
  provider = aws.us_east_1
  bucket   = aws_s3_bucket.cdn_logs.id
  rule {
    object_ownership = "BucketOwnerEnforced"
  }
}

resource "aws_s3_bucket_public_access_block" "cdn_logs" {
  provider                = aws.us_east_1
  bucket                  = aws_s3_bucket.cdn_logs.id
  block_public_acls       = true
  ignore_public_acls      = true
  block_public_policy     = true
  restrict_public_buckets = true
}

resource "aws_s3_bucket_server_side_encryption_configuration" "cdn_logs" {
  provider = aws.us_east_1
  bucket   = aws_s3_bucket.cdn_logs.id
  rule {
    apply_server_side_encryption_by_default {
      sse_algorithm = "AES256"
    }
  }
}

resource "aws_s3_bucket_lifecycle_configuration" "cdn_logs" {
  provider = aws.us_east_1
  bucket   = aws_s3_bucket.cdn_logs.id

  rule {
    id     = "expire-cdn-logs"
    status = "Enabled"
    filter {}

    expiration {
      days = var.cdn_log_days
    }

    abort_incomplete_multipart_upload {
      days_after_initiation = 1
    }
  }
}

resource "aws_s3_bucket_policy" "cdn_logs" {
  provider   = aws.us_east_1
  bucket     = aws_s3_bucket.cdn_logs.id
  depends_on = [aws_s3_bucket_public_access_block.cdn_logs]
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [
      {
        Sid       = "CloudFrontStandardLogs"
        Effect    = "Allow"
        Principal = { Service = "delivery.logs.amazonaws.com" }
        Action    = "s3:PutObject"
        Resource  = "${aws_s3_bucket.cdn_logs.arn}/*"
        Condition = {
          StringEquals = {
            "s3:x-amz-acl"      = "bucket-owner-full-control"
            "aws:SourceAccount" = data.aws_caller_identity.current.account_id
          }
          ArnLike = {
            "aws:SourceArn" = local.cdn_delivery_sources
          }
        }
      },
      {
        Sid       = "TlsOnly"
        Effect    = "Deny"
        Principal = "*"
        Action    = "s3:*"
        Resource  = [aws_s3_bucket.cdn_logs.arn, "${aws_s3_bucket.cdn_logs.arn}/*"]
        Condition = {
          Bool = { "aws:SecureTransport" = "false" }
        }
      }
    ]
  })
}

resource "aws_cloudwatch_log_delivery_destination" "cdn_logs" {
  provider      = aws.us_east_1
  name          = "${var.project}-cdn-logs"
  output_format = "w3c"

  delivery_destination_configuration {
    destination_resource_arn = aws_s3_bucket.cdn_logs.arn
  }

  depends_on = [aws_s3_bucket_policy.cdn_logs]
}

resource "aws_cloudwatch_log_delivery_source" "api_cdn" {
  provider     = aws.us_east_1
  name         = "${var.project}-api-cdn"
  log_type     = "ACCESS_LOGS"
  resource_arn = "arn:aws:cloudfront::${data.aws_caller_identity.current.account_id}:distribution/${var.api_distribution_id}"
}

resource "aws_cloudwatch_log_delivery_source" "media_cdn" {
  provider     = aws.us_east_1
  name         = "${var.project}-media-cdn"
  log_type     = "ACCESS_LOGS"
  resource_arn = aws_cloudfront_distribution.media.arn
}

resource "aws_cloudwatch_log_delivery" "api_cdn" {
  provider                 = aws.us_east_1
  delivery_source_name     = aws_cloudwatch_log_delivery_source.api_cdn.name
  delivery_destination_arn = aws_cloudwatch_log_delivery_destination.cdn_logs.arn

  s3_delivery_configuration {
    suffix_path = "api"
  }
}

resource "aws_cloudwatch_log_delivery" "media_cdn" {
  provider                 = aws.us_east_1
  delivery_source_name     = aws_cloudwatch_log_delivery_source.media_cdn.name
  delivery_destination_arn = aws_cloudwatch_log_delivery_destination.cdn_logs.arn

  s3_delivery_configuration {
    suffix_path = "media"
  }
}

output "media_cdn_domain" {
  description = "MEDIA_CDN_DOMAIN for the API"
  value       = aws_cloudfront_distribution.media.domain_name
}

output "media_cdn_key_pair_id" {
  description = "MEDIA_CDN_KEY_PAIR_ID for the API"
  value       = aws_cloudfront_public_key.media.id
}

output "media_cdn_distribution_id" {
  value = aws_cloudfront_distribution.media.id
}

output "cdn_log_bucket" {
  value = aws_s3_bucket.cdn_logs.bucket
}
